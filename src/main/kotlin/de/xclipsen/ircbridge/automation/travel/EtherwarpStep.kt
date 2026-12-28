package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.AotvNoInteract
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * One etherwarp of a bot onto a chosen block (the Auto Miner's travel): takes the Etherwarp AOTV through a hotbar key
 * press ([AutomationInput.selectHotbar]), holds sneak and waits until the feet stand (a run on ice slides on for
 * blocks), turns the camera precisely onto the middle of the block's visible part ([EtherwarpRays.bestAimPoint] from the
 * crouched eye, [HumanRotation] with slack 0), clicks once the server has the sneak and the rotation
 * ([HumanRotation.isSettledPrecise]) and the ray from the exact eye still hits the block, and watches the landing.
 * Only vanilla inputs, no packets: the hotbar, sneak, rotation and use packets come from vanilla.
 *
 * The caller keeps [AutomationInput] active, ticks [tick] every client tick and gets [Result.Landed], or [Result.Failed]
 * with [Result.Failed.refused] when the server turned the warp down (a refusal line, no teleport; [Result.Failed.noMana]
 * when for want of mana) and [Result.Failed.surprise] when a teleport went somewhere else. A landing counts once the
 * server moved the feet onto the landing cell, also a short warp of three blocks or less ([landingVerdict]). A click the
 * crosshair guard of [AutomationInput.clickUse] dropped was never sent: the step aims and clicks again instead of
 * reading it as a refusal ([clickDropped]). [finish] releases sneak and the camera. Client thread.
 *
 * Begun with an aim point, the step makes an instant transmission instead (the plain right click, standing, any
 * AOTV/AOTE): it aims so the transmission lands on the landing cell from where the feet stopped
 * ([Transmission.aimOnto]) and clicks once the server has no sneak and the prediction from the exact eye and
 * rotation still lands there. A warp that lands off its cell but where its own click can have sent it (a transmission
 * within its reach, an etherwarp on another block along its ray) is [Result.Failed.elsewhere], not a surprise: the caller
 * goes on from there.
 *
 * [beginRunning] is the same warp from a run (the Commission Macro's travel): the feet stay the caller's. While it runs
 * on, the AOTV comes into the hand and the camera follows a point on the target ([Phase.PREPARE]); sneak goes down only
 * shortly before an etherwarp's click. It clicks, a few ticks varied ([clickDelay]), as soon as the exact feet hit the
 * target robustly with both the rotation the server has and the camera's (a click on the ground is cast with the former,
 * any other with the latter), checked once more when vanilla consumes the click; a transmission takes any landing the
 * caller [accepts][beginRunning]. The camera belongs to the caller again once the click is sent ([isClickSent]).
 */
internal class EtherwarpStep(
	/** Its rays go past ladders ([LadderRays]): only to find out whether Hypixel's do. */
	private val pastLadders: Boolean = false,
	private val log: (String) -> Unit = {},
) {
	sealed interface Result {
		data object Running : Result

		class Landed(val ticks: Int) : Result

		/**
		 * [refused]: the server turned the click down ([noMana]: for want of mana, so the target itself is fine);
		 * [surprise]: a teleport landed where this click cannot have sent it (a failsafe); [elsewhere]: the click's own warp
		 * landed off the planned cell.
		 */
		class Failed(
			val reason: String,
			val refused: Boolean = false,
			val surprise: Boolean = false,
			val elsewhere: Boolean = false,
			val noMana: Boolean = false,
		) : Result
	}

	private enum class Phase { IDLE, SETTLE, AIM, PREPARE, LANDING }

	private var phase = Phase.IDLE
	private var phaseTicks = 0
	private var ticks = 0
	private var slot = -1
	private var target = EtherwarpRays.NONE
	private var landing = EtherwarpRays.NONE
	private var range = AotvItems.ETHERWARP_BASE_RANGE
	private var aimTries = 0
	/** Clicks of this warp the crosshair guard dropped when vanilla consumed them (never sent). */
	private var droppedClicks = 0
	/** Set for an instant transmission: the point the camera aims at. */
	private var aimPoint: DoubleArray? = null
	private var transmission = false
	/** From a run ([beginRunning]): no settling, and what the caller takes as a transmission's landing. */
	private var running = false
	private var accepts: (Long) -> Boolean = { false }
	private var instead: (Double, Double, Double) -> EtherwarpHops.Hop? = NOTHING
	/** Yaw and pitch of a running transmission that has no point to look at ([beginRunning]). */
	private var upright: FloatArray? = null
	private var pace = 1.0f
	/** Ticks left until the click once the aim hits, -1 before it does; ticks the sneak is down without a hit. */
	private var clickWait = -1
	private var sneakTicks = 0
	private var sightTicks = 0
	private var hiddenTicks = 0
	/** How far a running transmission went from where the feet could first click it. */
	private var reach = Double.NaN
	private var standForSight = false
	/** Ticks in a row a running warp could have clicked from where the feet stand, the camera on the target, and its ray missed ([missed]). */
	private var misses = 0
	/** Least ticks between the last warp's click and this one's, drawn per warp ([clickGap]). */
	private var gap = 0
	private val sent = FloatArray(2)
	private val aim = FloatArray(2)
	/** Where the last ray checked before a click went ([statusLine], a missed warp's log line). */
	private var lastRay = EtherwarpRays.NONE
	/** The feet of the last tick after a click, and their biggest move in one tick since. */
	private var lastX = 0.0
	private var lastY = 0.0
	private var lastZ = 0.0
	private var jump = 0.0
	private var clickX = 0.0
	private var clickY = 0.0
	private var clickZ = 0.0
	private var clickYaw = 0.0f
	private var clickPitch = 0.0f
	private var teleportsAtClick = 0
	/** Server teleports since the last click: the first one can be its warp, any further one is not. */
	val teleportsSinceClick: Int
		get() = serverTeleports - teleportsAtClick
	private var refusal: String? = null
	private val random = java.util.Random()

	val isActive: Boolean get() = phase != Phase.IDLE

	/** Clicked, waiting for the teleport: a position jump now is this warp's. */
	val isLanding: Boolean get() = phase == Phase.LANDING

	/** [isLanding] and vanilla has sent the click: the camera may go on to the next aim. */
	val isClickSent: Boolean get() = phase == Phase.LANDING && !AutomationInput.hasPendingClick()

	/** Ticks since the click while [isLanding]. */
	val flightTicks: Int get() = if (phase == Phase.LANDING) phaseTicks else 0

	/** The feet cell this warp lands on; a running transmission's is the one its click was cast onto. */
	val landingCell: Long get() = landing

	/**
	 * A running etherwarp that the creep does not get onto its target (sneaking for a while without a hit, a click the
	 * camera moved on from, or the next steps lose sight of the target): the caller stops walking so the aim can settle.
	 */
	val wantsStand: Boolean get() = phase == Phase.PREPARE && !transmission && (atLast || sneakTicks > CREEP_TICKS || droppedClicks > 0 || standForSight)

	/** Set by the caller of a running warp at the point it was planned from: an etherwarp slows down there, however far the turn. */
	var atLaunch = false

	/** Set by the caller of a running etherwarp where another step would lose sight of its target: it stands there. */
	var atLast = false

	/** Set by the caller of a running warp: ticks of its last speed the feet slide on without the keys. */
	var slide = 0.0

	/** Set by the caller of a running etherwarp: the keys are up, and the feet come to rest at its launch point or past it. */
	var rests = false

	/**
	 * Set by the caller of a running warp whose launch point is still ahead: the view stays within [VIEW_ASIDE] of this yaw, the
	 * feet's way. Not once the feet sneak for the click: they hardly get on any more.
	 */
	var along = Float.NaN
		set(yaw) {
			field = if (holdsSneak) Float.NaN else yaw
		}

	/** Set by the caller of a running warp after its click: another etherwarp follows, sneak stays down. */
	var staySneaking = false

	/** This warp holds sneak; the caller of a running one may hold it too (at an edge) and restores it to this afterwards. */
	var holdsSneak = false
		private set

	/** Tick the use click went out (for the bot's own-move window), or -1. */
	var clickTick = -1L
		private set

	/**
	 * Starts the warp onto [target] (the block; [landing] the feet cell after it) with the Etherwarp AOTV in hotbar
	 * [slot]; [range] is its etherwarp range. With [aimPoint] it is an instant transmission onto the cell [landing] with
	 * any AOTV/AOTE in [slot], [range] its transmission range, aimed at [aimPoint].
	 */
	fun begin(slot: Int, target: Long, landing: Long, range: Double, aimPoint: DoubleArray? = null) {
		this.slot = slot
		this.target = target
		this.landing = landing
		this.range = range
		this.aimPoint = aimPoint
		transmission = aimPoint != null
		upright = null
		running = false
		clickTick = -1L
		reset()
		HumanRotation.clear()
		sneak(!transmission)
		setPhase(Phase.SETTLE)
	}

	/**
	 * Starts a warp from a run (see the class doc): an etherwarp onto the block [target] or, with [transmission], one
	 * towards [aimPoint], a point on the target the camera turns to at [pace] (> 1 is slower). [accepts] says whether a
	 * transmission may land on a feet cell, [instead] what to warp to when the target is not to be had from the feet it gets.
	 * [upright]: the camera goes to this yaw and pitch instead, for a transmission along a ladder: right over the head every
	 * step of the feet would turn it all the way around to look at a point.
	 * A sneak held since the last warp stays down for an etherwarp.
	 */
	fun beginRunning(
		slot: Int, target: Long, landing: Long, range: Double, aimPoint: DoubleArray, transmission: Boolean, pace: Float,
		instead: (Double, Double, Double) -> EtherwarpHops.Hop? = NOTHING, upright: FloatArray? = null, accepts: (Long) -> Boolean,
	) {
		this.slot = slot
		this.target = target
		this.landing = landing
		this.range = range
		this.aimPoint = aimPoint
		this.transmission = transmission
		this.pace = pace
		this.accepts = accepts
		this.instead = instead
		this.upright = upright
		running = true
		gap = clickGap(random.nextDouble())
		lastX = Double.NaN
		reset()
		if (transmission) sneak(false)
		setPhase(Phase.PREPARE)
	}

	private fun sneak(down: Boolean) {
		holdsSneak = down
		AutomationInput.sneak = down
	}

	private fun reset() {
		aimTries = 0
		droppedClicks = 0
		refusal = null
		ticks = 0
		clickWait = -1
		sneakTicks = 0
		sightTicks = 0
		hiddenTicks = 0
		reach = Double.NaN
		standForSight = false
		misses = 0
		staySneaking = false
		atLaunch = false
		atLast = false
		rests = false
		along = Float.NaN
	}

	/**
	 * The warp is over (landed, failed or cancelled): lets go of sneak and the camera. [keepCamera] leaves the camera its
	 * motion for the caller's next aim, [keepSneak] the sneak for the next etherwarp.
	 */
	fun finish(keepCamera: Boolean = false, keepSneak: Boolean = false) {
		if (phase == Phase.IDLE) return
		phase = Phase.IDLE
		if (!keepSneak) sneak(false)
		if (!keepCamera) HumanRotation.clear()
	}

	/** A chat or action-bar line while the warp runs: Hypixel's refusals end the wait for the landing early. */
	fun onMessage(text: String) {
		if (phase != Phase.LANDING && phase != Phase.AIM && phase != Phase.PREPARE) return
		refusalOf(text)?.let { refusal = it }
	}

	fun tick(client: Minecraft): Result {
		val player = client.player ?: return fail("no player")
		ticks++
		phaseTicks++
		if (ticks > TOTAL_TIMEOUT_TICKS) return fail("took longer than ${TOTAL_TIMEOUT_TICKS / 20} s")
		return when (phase) {
			Phase.IDLE -> Result.Failed("not started")
			Phase.SETTLE -> tickSettle(player)
			Phase.AIM -> tickAim(client, player)
			Phase.PREPARE -> tickPrepare(client, player)
			Phase.LANDING -> tickLanding(player)
		}
	}

	private fun tickSettle(player: LocalPlayer): Result {
		sneak(!transmission)
		if (!usable(player)) return fail("the Aspect left hotbar slot ${slot + 1}")
		if (!AutomationInput.selectHotbar(player, slot)) {
			return if (phaseTicks > SELECT_TIMEOUT_TICKS) fail("could not take the Aspect") else Result.Running
		}
		val motion = player.deltaMovement
		val still = player.onGround() && motion.x * motion.x + motion.z * motion.z < STILL_SPEED_SQ
		if (!still && phaseTicks < SETTLE_TIMEOUT_TICKS) return Result.Running
		if (!startAim(player)) {
			return fail(
				if (transmission) "no transmission lands on ${short(landing)} from where the feet stopped" else "the target is not in sight from where the feet stopped",
			)
		}
		setPhase(Phase.AIM)
		return Result.Running
	}

	private fun tickAim(client: Minecraft, player: LocalPlayer): Result {
		sneak(!transmission)
		if (!usable(player)) return fail("the Aspect left hotbar slot ${slot + 1}")
		if (player.inventory.selectedSlot != slot) {
			AutomationInput.selectHotbar(player, slot)
			return Result.Running
		}
		if (phaseTicks > AIM_TIMEOUT_TICKS) return fail("timed out while aiming")
		if (!HumanRotation.isSettledPrecise(player)) return Result.Running
		// The server decides etherwarp or instant transmission by the sneak it has seen.
		if (player.lastSentInput.shift() == transmission) return Result.Running
		if (client.gui.screen() != null || !AutomationInput.canClickThisTick()) return Result.Running
		if (!hits(player)) {
			// The feet or the crouch moved the eye since the aim: once more from here.
			if (++aimTries > MAX_AIM_TRIES) return fail("the aim kept missing the target")
			if (!startAim(player)) return fail("the target is not in sight any more")
			return Result.Running
		}
		return click(client, player)
	}

	private fun click(client: Minecraft, player: LocalPlayer): Result {
		val level = client.level
		// An open fence gate, button or lever under the crosshair would take the click instead of the AOTV.
		WarpBlocks.useClickTaker(level, AotvNoInteract.effectiveHit(client.hitResult, player))?.let {
			return if (running) Result.Running else fail("the crosshair is on an interactable block ($it)")
		}
		val clicked = AutomationInput.clickUse(client) { hit ->
			val now = Minecraft.getInstance().player
			// The camera of a running warp turned on since: what it hits now is what goes out.
			WarpBlocks.useClickTaker(level, AotvNoInteract.effectiveHit(hit, now)) ?: when {
				!running || now == null -> null
				!runningHit(now) -> "the camera left the target"
				else -> {
					// And the feet ran on for a tick: how far the teleport goes counts from here.
					clickX = now.x
					clickY = now.y
					clickZ = now.z
					clickYaw = now.yRot
					clickPitch = now.xRot
					null
				}
			}
		}
		if (!clicked) return Result.Running
		clickTick = HotbarSwapGuard.currentTick()
		clickX = player.x
		clickY = player.y
		clickZ = player.z
		clickYaw = player.yRot
		clickPitch = player.xRot
		lastX = player.x
		lastY = player.y
		lastZ = player.z
		jump = 0.0
		teleportsAtClick = serverTeleports
		refusal = null
		if (AotvItems.isAotv(player.inventory.getItem(slot))) AotvMana.beginCostObservation(!transmission)
		log(
			"${if (transmission) "TRANSMISSION CLICK" else "CLICK"} at ${AutomationDebug.xyz(player.x, player.y, player.z)} onto ${short(target)} " +
				"rot=${AutomationDebug.rot(player.yRot, player.xRot)}${if (transmission) "" else " clear=${clearance(player)}"}",
		)
		setPhase(Phase.LANDING)
		return Result.Running
	}

	/** A running warp until its click: hand, camera, sneak and click, each as early as it can, while the caller runs on. */
	private fun tickPrepare(client: Minecraft, player: LocalPlayer): Result {
		if (!usable(player)) return fail("the Aspect left hotbar slot ${slot + 1}")
		val held = AutomationInput.selectHotbar(player, slot)
		if (!held && phaseTicks > SELECT_TIMEOUT_TICKS) return fail("could not take the Aspect")
		val level = client.level ?: return Result.Running
		val cells = cells(level)
		// The camera follows the moving aim a little late: it aims from where the feet are by the time it is there.
		val lead = if (lastX.isNaN()) 0.0 else AIM_LEAD_TICKS
		val stepX = (player.x - lastX).orZero()
		val stepZ = (player.z - lastZ).orZero()
		val feetX = player.x + stepX * lead
		val feetY = player.y + (player.y - lastY).orZero() * lead
		val feetZ = player.z + stepZ * lead
		val eyeY = feetY + if (transmission) EtherwarpRays.STAND_EYE_HEIGHT else EtherwarpRays.SNEAK_EYE_HEIGHT
		val still = stepX * stepX + stepZ * stepZ < STILL_SPEED_SQ
		// Feet that stop see it from where they come to rest, or not at all.
		val stops = rests && !transmission && player.onGround()
		val fromX = if (stops) player.x + stepX * (slide - 1.0) else feetX
		val fromZ = if (stops) player.z + stepZ * (slide - 1.0) else feetZ
		lastX = player.x
		lastY = player.y
		lastZ = player.z
		val gone = when {
			misses > MAX_MISSES -> "no hit from where the feet stand"
			transmission -> if (keepLanding(cells, feetX, feetY, feetZ, still)) null else "it lands beside the way"
			keepSight(cells, feetX, eyeY, feetZ, stepX, stepZ) || stops && aimsAgain(cells, fromX, eyeY, fromZ) -> null
			stops || still && player.onGround() && ++hiddenTicks > MAX_HIDDEN_TICKS -> "the target went out of sight"
			else -> {
				// Short of the launch point they go on to it.
				standForSight = false
				null
			}
		}
		if (gone != null && !turnOn(cells, fromX, feetY, fromZ)) return fail(gone)
		val point = aimPoint ?: return fail("no aim point")
		val fixed = upright
		if (fixed != null) {
			fixed.copyInto(aim)
		} else if (!transmission || !atLaunch || !Transmission.aimOnto(cells, feetX, feetY, feetZ, point[0], point[1], point[2], range, landing, aim)) {
			EtherwarpRays.rotationTo(feetX, eyeY, feetZ, point[0], point[1], point[2]).copyInto(aim)
		}
		val off = if (along.isNaN()) 0.0f else Mth.wrapDegrees(aim[0] - along)
		val early = abs(off) > VIEW_ASIDE
		val yaw = if (early) along + off.coerceIn(-VIEW_ASIDE, VIEW_ASIDE) else aim[0]
		HumanRotation.setTarget(player, yaw, aim[1], track = phaseTicks > 1, pace = pace)
		if (early) {
			// Something holds the feet short of the launch point.
			misses = missed(misses, still, player.yRot - yaw, player.xRot - aim[1])
			return Result.Running
		}
		// In the pose of a swim the eye is somewhere else.
		val ready = held && !player.isSwimming && client.gui.screen() == null && canClick()
		if (!transmission) {
			if (!holdsSneak && held && (atLaunch || HumanRotation.remainingNanos() < SNEAK_LEAD_NANOS)) {
				if (EtherwarpRays.hitsRobustly(cells, feetX, eyeY, feetZ, aim[0], aim[1], target, range)) {
					sneak(true)
				} else if (ready) {
					// Not even the aim itself hits from here.
					misses = missed(misses, still, player.yRot - aim[0], player.xRot - aim[1])
				}
			}
			if (holdsSneak) sneakTicks++
		}
		// The server decides etherwarp or instant transmission by the sneak it has seen.
		if (!ready || holdsSneak == transmission || player.lastSentInput.shift() == transmission) return Result.Running
		if (!runningHit(player)) {
			misses = missed(misses, still, player.yRot - aim[0], player.xRot - aim[1])
			return Result.Running
		}
		// It hits, but a gate, button or lever under the crosshair would take the click: from feet that stand that stays so.
		if (WarpBlocks.useClickTaker(level, AotvNoInteract.effectiveHit(client.hitResult, player)) != null) {
			if (missed(0, still, player.yRot - aim[0], player.xRot - aim[1]) > 0) misses = MAX_MISSES + 1
			return Result.Running
		}
		misses = 0
		// A step further it did not hit any more when the last click went out: this one goes from feet that stand.
		if (droppedClicks > 0 && !transmission && !still) return Result.Running
		if (clickWait < 0) clickWait = clickDelay(random.nextDouble())
		if (clickWait-- > 0) return Result.Running
		return click(client, player)
	}

	/**
	 * Every [SIGHT_TICKS], at the launch point every tick: another aim point on the target when the current one went out of
	 * sight from the eye, false when it shows no part. At the launch point the feet stop when another step would lose the target.
	 */
	private fun keepSight(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, stepX: Double, stepZ: Double): Boolean {
		val near = atLaunch || wantsStand
		if (!near && ++sightTicks < SIGHT_TICKS) return true
		sightTicks = 0
		if (!aimsAgain(cells, eyeX, eyeY, eyeZ)) return false
		hiddenTicks = 0
		if (near && !standForSight) standForSight = shown(cells, eyeX + stepX * slide, eyeY, eyeZ + stepZ * slide) == null
		return true
	}

	/** The aim point is one the eye sees; false when it sees none on the target. */
	private fun aimsAgain(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double): Boolean {
		aimPoint = shown(cells, eyeX, eyeY, eyeZ) ?: return false
		return true
	}

	/** A point on the etherwarp's target the eye sees: the one it aims at as long as it can. */
	private fun shown(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double): DoubleArray? {
		aimPoint?.let { point ->
			val rotation = EtherwarpRays.rotationTo(eyeX, eyeY, eyeZ, point[0], point[1], point[2])
			if (EtherwarpRays.hitsRobustly(cells, eyeX, eyeY, eyeZ, rotation[0], rotation[1], target, range)) return point
		}
		return EtherwarpRays.bestAimPoint(cells, eyeX, eyeY, eyeZ, target, range, random.nextLong() or 1L)
	}

	/** From the launch point on the transmission still brings the feet onto the way: onto its cell, or onto the one they reach by now. */
	private fun keepLanding(cells: WarpCells, x: Double, y: Double, z: Double, still: Boolean): Boolean {
		val fixed = upright
		if (fixed != null) {
			val cell = Transmission.landingCell(cells, x, y, z, fixed[0], fixed[1], range)
			if (cell != EtherwarpRays.NONE && accepts(cell) || turnOn(cells, x, y, z)) {
				hiddenTicks = 0
				return true
			}
			return !canClick() || ++hiddenTicks <= MAX_BESIDE_TICKS
		}
		val point = aimPoint ?: return false
		val away = hypot(BlockPos.getX(landing) + 0.5 - x, BlockPos.getZ(landing) + 0.5 - z)
		if (reach.isNaN() && atLaunch) reach = away
		// The feet run up to it while the click has to wait: a player looks on along the way and not down at their feet.
		val closer = away < reach - CLOSER_BLOCKS
		val lands = !atLaunch || (accepts(landing) && Transmission.aimOnto(cells, x, y, z, point[0], point[1], point[2], range, landing, aim))
		if ((lands && !closer) || turnOn(cells, x, y, z) || lands) {
			hiddenTicks = 0
			return true
		}
		// Running on they may get to where there is one again.
		if (still) hiddenTicks += STILL_BESIDE_TICKS else if (canClick()) hiddenTicks++
		return hiddenTicks <= MAX_BESIDE_TICKS
	}

	/** So long after the last warp's click that this one's may follow. */
	private fun canClick(): Boolean = AutomationInput.canClickThisTick() && (clickTick < 0 || HotbarSwapGuard.currentTick() - clickTick >= gap)

	/** Goes on with what the caller warps to [instead] from the feet at ([x], [y], [z]); false without it, also when it is the same again (along a ladder with the same pitch). */
	private fun turnOn(cells: WarpCells, x: Double, y: Double, z: Double): Boolean {
		val hop = instead(x, y, z)?.takeIf { hop -> hop.target != target || upright?.let { it[1] != hop.pitch } == true } ?: return false
		target = hop.target
		landing = hop.landing
		aimPoint = hop.aimPoint
		if (upright != null) upright = floatArrayOf(hop.yaw, hop.pitch)
		if (!transmission) aimPoint = shown(cells, x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z) ?: return false
		hiddenTicks = 0
		misses = 0
		reach = Double.NaN
		return true
	}

	/**
	 * A click from the exact feet now does what this running warp is for, both with the rotation the server has and with
	 * the camera's: the etherwarp hits the target robustly, the transmission lands on a cell the caller takes (which
	 * becomes the landing cell).
	 */
	private fun runningHit(player: LocalPlayer): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = cells(level)
		HumanRotation.lastSent(player, sent)
		if (transmission) {
			if (!acceptedLanding(cells, player, sent[0], sent[1])) return false
			return acceptedLanding(cells, player, player.yRot, player.xRot)
		}
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		return EtherwarpRays.hitsRobustly(cells, player.x, eyeY, player.z, sent[0], sent[1], target, range, RUNNING_MARGIN) &&
			EtherwarpRays.hitsRobustly(cells, player.x, eyeY, player.z, player.yRot, player.xRot, target, range, RUNNING_MARGIN)
	}

	private fun acceptedLanding(cells: WarpCells, player: LocalPlayer, yaw: Float, pitch: Float): Boolean {
		val cell = Transmission.landingCell(cells, player.x, player.y, player.z, yaw, pitch, range)
		lastRay = cell
		if (cell == EtherwarpRays.NONE || !accepts(cell)) return false
		landing = cell
		return true
	}

	private fun tickLanding(player: LocalPlayer): Result {
		// The camera stays on the aim until vanilla has sent the click; then the mouse and sneak may go.
		if (!running && !AutomationInput.hasPendingClick() && HumanRotation.isActive) HumanRotation.clear()
		// The guard dropped the click when vanilla consumed it: nothing went out, so this is no refusal of the target.
		if (clickDropped(clickTick, AutomationInput.lastDroppedUseClickTick, AutomationInput.hasPendingClick())) {
			clickTick = -1L
			if (++droppedClicks > MAX_DROPPED_CLICKS) return fail("the crosshair guard dropped the click $droppedClicks times")
			if (running) {
				clickWait = 0
				setPhase(Phase.PREPARE)
				return Result.Running
			}
			log("CLICK dropped by the crosshair guard ($droppedClicks/$MAX_DROPPED_CLICKS): aiming again")
			if (!startAim(player)) return fail("the target is not in sight any more")
			setPhase(Phase.AIM)
			return Result.Running
		}
		val dx = player.x - clickX
		val dy = player.y - clickY
		val dz = player.z - clickZ
		val moved = sqrt(dx * dx + dy * dy + dz * dz)
		// Running on after the click covers blocks too: only a jump within one tick is a teleport.
		jump = maxOf(jump, sqrt(sq(player.x - lastX) + sq(player.y - lastY) + sq(player.z - lastZ)))
		lastX = player.x
		lastY = player.y
		lastZ = player.z
		if (running && !transmission && !staySneaking && !AutomationInput.hasPendingClick() && phaseTicks > SNEAK_RELEASE_TICKS) sneak(false)
		val teleported = serverTeleports != teleportsAtClick
		val verdict = landingVerdict(if (running) jump else moved, teleported, landedOn(player), phaseTicks, if (transmission) range / 2.0 else JUMP_DISTANCE)
		if (verdict == LandingVerdict.LANDED) return Result.Landed(ticks)
		if (verdict == LandingVerdict.ELSEWHERE) {
			val own = if (transmission) moved <= range + TRANSMISSION_SLACK else landedOnRay(player)
			if (own) {
				return fail(
					"the ${if (transmission) "transmission" else "etherwarp"} landed at ${AutomationDebug.xyz(player.x, player.y, player.z)} instead of ${short(landing)}",
					elsewhere = true,
				)
			}
			return fail(
				"a teleport went to ${AutomationDebug.xyz(player.x, player.y, player.z)} instead of ${short(landing)}",
				surprise = true,
			)
		}
		refusal?.let {
			// A transmission cut short by a wall says "There are blocks in the way!" and still goes as far as it can.
			val mayStillLand = transmission && !isManaRefusal(it) && phaseTicks <= BLOCKED_TRANSMISSION_TICKS
			if (!mayStillLand) return fail("the server refused: $it", refused = true, noMana = isManaRefusal(it))
		}
		if (phaseTicks > LANDING_TIMEOUT_TICKS) return fail("no teleport ${phaseTicks} ticks after the click", refused = true)
		return Result.Running
	}

	/** The world as this warp goes through it. */
	private fun cells(level: ClientLevel): WarpCells = EtherwarpRays.levelCells(level).let { if (transmission || pastLadders) it else LadderRays.of(it) }

	/** Aims at the middle of the target's visible part from the crouched eye; false when no ray reaches it. */
	private fun startAim(player: LocalPlayer): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = cells(level)
		aimPoint?.let { point ->
			val rotation = FloatArray(2)
			if (!Transmission.aimOnto(cells, player.x, player.y, player.z, point[0], point[1], point[2], range, landing, rotation)) return false
			HumanRotation.setTarget(player, rotation[0], rotation[1], durationMs = LOOK_MS, snappy = true)
			return true
		}
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val point = EtherwarpRays.bestAimPoint(cells, player.x, eyeY, player.z, target, range, random.nextLong().takeIf { it != 0L } ?: 1L)
			?: return false
		val rotation = EtherwarpRays.rotationTo(player.x, eyeY, player.z, point[0], point[1], point[2])
		if (!EtherwarpRays.hitsRobustly(cells, player.x, eyeY, player.z, rotation[0], rotation[1], target, range)) return false
		HumanRotation.setTarget(player, rotation[0], rotation[1], durationMs = LOOK_MS, snappy = true)
		return true
	}

	/**
	 * The etherwarp ray from the exact crouched eye and rotation of this tick hits the target and touches no edge on its
	 * way; for a transmission, its landing from the exact feet and rotation is the landing cell.
	 */
	private fun hits(player: LocalPlayer): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		if (transmission) {
			return Transmission.landsOn(cells(level), player.x, player.y, player.z, player.yRot, player.xRot, range, landing)
		}
		return EtherwarpRays.hitsClearly(
			cells(level), player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z, player.yRot, player.xRot, target, range,
		)
	}

	/** [EtherwarpRays.clearance] of the click going out now, for the log. */
	private fun clearance(player: LocalPlayer): String {
		val level = Minecraft.getInstance().level ?: return "-"
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		return AutomationDebug.d3(EtherwarpRays.clearanceAt(cells(level), player.x, eyeY, player.z, player.yRot, player.xRot, range, target))
	}

	/** The feet stand on a block the click's etherwarp ray touched: another one than planned, but this click's warp. */
	private fun landedOnRay(player: LocalPlayer): Boolean {
		val direction = EtherwarpRays.look(clickYaw, clickPitch)
		return EtherwarpRays.landingOffRay(
			clickX, clickY + EtherwarpRays.SNEAK_EYE_HEIGHT, clickZ, direction[0], direction[1], direction[2], range, player.x, player.y, player.z,
		) <= OWN_LANDING_OFF_RAY + (if (running) RUNNING_TOLERANCE else 0.0)
	}

	private fun landedOn(player: LocalPlayer): Boolean {
		// Running feet are already a step on in the tick they land.
		val tolerance = LANDING_TOLERANCE + if (running) RUNNING_TOLERANCE else 0.0
		return abs(player.x - (BlockPos.getX(landing) + 0.5)) < tolerance &&
			abs(player.z - (BlockPos.getZ(landing) + 0.5)) < tolerance &&
			abs(player.y - BlockPos.getY(landing)) < LANDING_Y_TOLERANCE + if (running) RUNNING_Y_TOLERANCE else 0.0
	}

	private fun sq(value: Double): Double = value * value

	/** A move since the last tick; none before the first, a teleport is none either. */
	private fun Double.orZero(): Double = if (abs(this) < JUMP_DISTANCE) this else 0.0

	private fun fail(reason: String, refused: Boolean = false, surprise: Boolean = false, elsewhere: Boolean = false, noMana: Boolean = false): Result {
		log("FAILED in $phase after ${ticks}t: $reason")
		finish(keepCamera = running)
		return Result.Failed(reason, refused, surprise, elsewhere, noMana)
	}

	/** The item in [slot] still does this step's teleport: an Etherwarp AOTV, or any Aspect for a transmission. */
	private fun usable(player: LocalPlayer): Boolean {
		val stack = player.inventory.getItem(slot)
		return if (transmission) AotvItems.transmits(stack) else AotvItems.hasEtherwarp(stack)
	}

	private fun setPhase(next: Phase) {
		phase = next
		phaseTicks = 0
	}

	fun statusLine(): String =
		"phase=$phase kind=${if (transmission) "transmission" else "etherwarp"} ticks=$ticks slot=${slot + 1} target=${if (target == EtherwarpRays.NONE) "none" else short(target)} tries=$aimTries " +
			"refusal=${refusal ?: "-"} dropped=$droppedClicks ray=${if (lastRay == EtherwarpRays.NONE) "none" else short(lastRay)}"

	/** What the feet did since the click: still waiting, landed on the landing cell, or moved somewhere else. */
	internal enum class LandingVerdict { WAIT, LANDED, ELSEWHERE }

	companion object {
		/** Server position packets (netty thread, `ClientConnectionMixin`): a landing counts once one arrived. */
		@Volatile
		var serverTeleports = 0
			private set

		fun onServerTeleport() {
			serverTeleports++
		}

		/**
		 * Hypixel's word on a use of the AOTV that did not warp, from a chat or action-bar line, or null: blocks in the
		 * way, no valid target, too little mana.
		 */
		fun refusalOf(text: String): String? {
			val plain = net.minecraft.ChatFormatting.stripFormatting(text).orEmpty()
			return REFUSALS.firstOrNull { plain.contains(it, ignoreCase = true) }
		}

		private val REFUSALS = listOf("There are blocks in the way", "No valid etherwarp target", "not have enough mana", "Not enough mana")

		/** A refusal of [refusalOf] for want of mana: the target is fine, the warp only has to wait. */
		fun isManaRefusal(refusal: String): Boolean = refusal.contains("mana", ignoreCase = true)

		/**
		 * The landing after the click: [moved] blocks from the click position (from a run: the feet's biggest move within one
		 * tick since, as they run on until the teleport), [teleported] once a server position packet
		 * came, [onLanding] the feet on the landing cell, [ticksSinceClick]. A teleport onto the landing cell is the warp at
		 * any distance (a target two or three blocks away moves the feet that little); a jump beyond [JUMP_DISTANCE] is a
		 * teleport too, on the landing cell or [LandingVerdict.ELSEWHERE]; once the position packet came, one beyond [least] is, as
		 * some transmissions go only a few blocks.
		 */
		internal fun landingVerdict(moved: Double, teleported: Boolean, onLanding: Boolean, ticksSinceClick: Int, least: Double = JUMP_DISTANCE): LandingVerdict = when {
			teleported && onLanding -> LandingVerdict.LANDED
			moved > JUMP_DISTANCE && (teleported || ticksSinceClick > 1) || teleported && moved > least -> if (onLanding) LandingVerdict.LANDED else LandingVerdict.ELSEWHERE
			else -> LandingVerdict.WAIT
		}

		/**
		 * The use click of [clickTick] was dropped by the crosshair guard of [AutomationInput.clickUse] when vanilla consumed
		 * it ([droppedTick], [AutomationInput.lastDroppedUseClickTick]) and none is [pending]: nothing was sent.
		 */
		internal fun clickDropped(clickTick: Long, droppedTick: Long, pending: Boolean): Boolean =
			!pending && clickTick >= 0L && droppedTick == clickTick

		/**
		 * [misses] after one more tick that could have clicked and whose ray missed: only feet that stand [still] with the camera
		 * on the aim ([yawOff], [pitchOff] degrees beside it) tell that it will not hit from there.
		 */
		internal fun missed(misses: Int, still: Boolean, yawOff: Float, pitchOff: Float): Int =
			if (still && abs(Mth.wrapDegrees(yawOff)) < AIMED_ANGLE && abs(pitchOff) < AIMED_ANGLE) misses + 1 else 0

		/**
		 * Ticks between an aim that hits and its click for a random [roll] in 0..1: mostly none or one, now and then two or
		 * three, like a player who clicks when the crosshair is there.
		 */
		internal fun clickDelay(roll: Double): Int = CLICK_DELAY_SHARES.indexOfFirst { roll < it }.let { if (it < 0) CLICK_DELAY_SHARES.size else it }

		/**
		 * Least ticks between two warps' clicks for a random [roll] in 0..1: 5 to 8, mostly the low end. A server that
		 * lands the player within a tick or two would otherwise be clicked at faster than a player does.
		 */
		internal fun clickGap(roll: Double): Int = MIN_CLICK_GAP + (roll * roll * CLICK_GAP_SPREAD).toInt()

		private const val MIN_CLICK_GAP = 5
		private const val CLICK_GAP_SPREAD = 4.0

		/** Shares of clicks after at most 0, 1 and 2 ticks; the rest takes 3. */
		private val CLICK_DELAY_SHARES = doubleArrayOf(0.45, 0.8, 0.95)

		private fun short(cell: Long): String = "${BlockPos.getX(cell)},${BlockPos.getY(cell)},${BlockPos.getZ(cell)}"

		private const val TOTAL_TIMEOUT_TICKS = 120
		private const val SELECT_TIMEOUT_TICKS = 20
		/** At most this long for a slide to stop before aiming from wherever the feet are. */
		private const val SETTLE_TIMEOUT_TICKS = 30
		private const val AIM_TIMEOUT_TICKS = 50
		/** Hypixel answers a click within a few ticks; a lag spike is covered. */
		private const val LANDING_TIMEOUT_TICKS = 30
		private const val MAX_AIM_TRIES = 2
		/** Dropped clicks retried before the warp gives up (not as a refusal: the target may be fine). */
		private const val MAX_DROPPED_CLICKS = 3
		private const val STILL_SPEED_SQ = 0.02 * 0.02
		/** The camera is on the aim when it is this close to it (degrees). */
		private const val AIMED_ANGLE = 3.0f
		/** A move this far in one go after the click is the teleport. */
		private const val JUMP_DISTANCE = 3.0
		private const val LANDING_TOLERANCE = 0.6
		private const val LANDING_Y_TOLERANCE = 1.0
		/** A transmission that moved the feet at most its range plus this missed its cell; further is a foreign teleport. */
		private const val TRANSMISSION_SLACK = 2.0
		/** The centre of a block an etherwarp ray touches is at most half its diagonal off the ray; a little rounding on top. */
		private const val OWN_LANDING_OFF_RAY = 1.0
		/** After "blocks in the way" a transmission's shortened teleport may still come this many ticks after the click. */
		private const val BLOCKED_TRANSMISSION_TICKS = 12
		/** Extra landing tolerance (blocks) of a running warp: the feet move on in the tick they land. */
		private const val RUNNING_TOLERANCE = 0.7
		/** They may be up the next step by then. */
		private const val RUNNING_Y_TOLERANCE = 1.0
		/**
		 * A running warp aims from where the feet are this many ticks later: the camera follows a moving aim about one and a
		 * half ticks late, and the click goes with its rotation of now and of the next tick start.
		 */
		private const val AIM_LEAD_TICKS = 1.0
		/** A running etherwarp's rays must hit with this share of the margin the aim point was chosen with. */
		private const val RUNNING_MARGIN = 0.5
		/** Sneak goes down once a running etherwarp's turn needs at most this long (two ticks). */
		private const val SNEAK_LEAD_NANOS = 100_000_000L
		/** A running etherwarp lets go of sneak this many ticks after its click, unless another follows. */
		private const val SNEAK_RELEASE_TICKS = 3
		/** A running etherwarp checks its aim point's sight this often ([keepSight]). */
		private const val SIGHT_TICKS = 3
		/** So far off the way (degrees) the view goes before the launch point ([along]): a little less than where the keys go up ([WalkSteering.AIMS_BESIDE]). */
		private const val VIEW_ASIDE = 40.0f
		/** After this many ticks without a target in sight, without a landing on the way, or without a hit from where the feet stand it is another one or none. */
		private const val MAX_HIDDEN_TICKS = 2
		private const val MAX_BESIDE_TICKS = 5
		/** A tick of feet that stand counts for so many of them. */
		private const val STILL_BESIDE_TICKS = 3
		private const val MAX_MISSES = 6
		/** Feet so many blocks closer to a transmission's landing look for one further on. */
		private const val CLOSER_BLOCKS = 3.0
		private val NOTHING = { _: Double, _: Double, _: Double -> null }
		/** It creeps on this long without a hit before it stands. */
		private const val CREEP_TICKS = 10
		/** The etherwarp waypoint assist's default turn time. */
		private val LOOK_MS = 90..150
	}
}

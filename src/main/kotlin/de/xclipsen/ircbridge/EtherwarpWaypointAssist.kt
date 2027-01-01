package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.autominer.AutoMinerBot
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AotvNoInteract
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.safety.BotStopCause
import de.xclipsen.ircbridge.divan.DivanTreasureMacro
import de.xclipsen.ircbridge.fairysouls.AutoFairySoulsBot
import de.xclipsen.ircbridge.mobkill.MobKillingBot
import de.xclipsen.ircbridge.path.PathBot
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Etherwarp waypoint assist, triggered by the "Etherwarp waypoint" profile action: picks the next etherwarp waypoint of
 * an ordered route on the current island, switches to the Etherwarp AOTV through hotbar key presses (never a 0-tick
 * swap), turns the real camera there with a humanized move while sneaking, re-predicts the etherwarp ray and only then
 * clicks the use key. After the landing it advances the route and swaps back to the previous slot. No packet is
 * modified or spoofed: vanilla sends the slot, sneak, rotation and use packets from these genuine inputs.
 *
 * A running Hideonleaf bot is stopped first and stays stopped. The mouse is locked from the press until the click.
 */
object EtherwarpWaypointAssist {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/etherwarp")

	private enum class State {
		IDLE,
		SELECT,
		AIM,
		WAIT_LANDING,
		/** Chained etherwarp: short pause on the landing before aiming at the next etherwarp waypoint. */
		CHAIN_PAUSE,
		RESTORE,
	}

	private val random = java.util.Random()
	private var state = State.IDLE
	private var stateTicks = 0
	private var target: WaypointFeature.EtherwarpLookup.Target? = null
	private var targetCell = EtherwarpRays.NONE
	private var landingCell = EtherwarpRays.NONE
	private var aotvSlot = -1
	private var previousSlot = -1
	private var aimSeed = 0L
	private var aimValid = false
	private var aimYaw = 0.0f
	private var aimPitch = 0.0f
	/** World point the aim looks at; a moving player keeps looking at it from the position predicted for the click. */
	private var aimPointX = 0.0
	private var aimPointY = 0.0
	private var aimPointZ = 0.0
	private var aimAttempts = 0
	private var settledTicks = 0
	private var settleTarget = 1
	private var lastResult = "none"
	/** Chained etherwarp: more warps may follow this one; a second key press clears it. */
	private var chaining = false
	private var chainStart = -1
	private var chainWarps = 0
	private var chainPauseTicks = 0
	/** Quick re-aims after a missed click check while moving, for this warp. */
	private var movingCorrections = 0
	private var startYaw = 0.0f
	private var startPitch = 0.0f
	/** RESTORE turns the camera back to [startYaw]/[startPitch] ("look back" option, after a click). */
	private var lookingBack = false
	private var slotRestored = false
	/** Server position packets since the click (netty thread); a landing only counts after one. */
	@Volatile
	private var serverTeleports = 0

	val isActive: Boolean
		get() = state != State.IDLE

	/** Profile action: starts one assisted etherwarp to the next etherwarp waypoint. A press while one runs is ignored. */
	fun trigger(client: Minecraft) {
		if (state != State.IDLE) {
			// A press during a chain stops it: a warp not yet clicked is cancelled, one in the air still lands.
			if (chaining) stopChain(client.player)
			return
		}
		val player = client.player ?: return
		if (client.level == null) return
		val lookup = WaypointFeature.nextEtherwarpTarget(player.position())
		if (lookup is WaypointFeature.EtherwarpLookup.Unavailable) {
			feedback(lookup.message)
			return
		}
		val next = lookup as WaypointFeature.EtherwarpLookup.Target
		val slot = AotvItems.findEtherwarpSlot(player)
		if (slot < 0) {
			feedback("No Aspect of the Void with Etherwarp in your hotbar.")
			return
		}
		if (HideonleafBot.isRunning) {
			HideonleafBot.stop("paused by the etherwarp waypoint keybind", BotStopCause.USER)
			feedback("Hideonleaf bot paused for the etherwarp; start it again when you want.", ChatFormatting.YELLOW)
		}
		if (AutoMinerBot.isRunning) {
			val label = AutoMinerBot.runningLabel()
			AutoMinerBot.stop("paused by the etherwarp waypoint keybind", BotStopCause.USER)
			feedback("$label paused for the etherwarp; start it again when you want.", ChatFormatting.YELLOW)
		}
		if (DivanTreasureMacro.isRunning) {
			DivanTreasureMacro.stop("paused by the etherwarp waypoint keybind", BotStopCause.USER)
			feedback("Divan Treasure Macro paused for the etherwarp; start it again when you want.", ChatFormatting.YELLOW)
		}
		if (MobKillingBot.isRunning) {
			MobKillingBot.stop("paused by the etherwarp waypoint keybind", BotStopCause.USER)
			feedback("Mob Killing paused for the etherwarp; start it again when you want.", ChatFormatting.YELLOW)
		}
		if (AutoFairySoulsBot.isRunning) {
			AutoFairySoulsBot.stop("paused by the etherwarp waypoint keybind", BotStopCause.USER)
			feedback("Auto Fairy Souls paused for the etherwarp; start it again when you want.", ChatFormatting.YELLOW)
		}
		PathBot.stop("the etherwarp waypoint keybind took over", BotStopCause.USER)
		target = next
		targetCell = BlockPos.asLong(next.x, next.y, next.z)
		landingCell = EtherwarpRays.NONE
		aotvSlot = slot
		previousSlot = player.inventory.selectedSlot
		startYaw = player.yRot
		startPitch = player.xRot
		lookingBack = false
		aimSeed = random.nextLong().takeIf { it != 0L } ?: 1L
		aimValid = false
		aimAttempts = 0
		movingCorrections = 0
		settledTicks = 0
		val clickDelay = XclipsenIrcBridgeClient.instance?.config()?.waypointEtherwarpClickDelayTicks ?: DEFAULT_CLICK_DELAY_TICKS
		// Clicks on the first tick the aim is settled, plus the configured extra wait.
		settleTarget = 1 + clickDelay
		val config = XclipsenIrcBridgeClient.instance?.config()
		// Only a chain point can warp on, decided per landing; on a plain one a second press has nothing to stop.
		chaining = next.chain
		chainStart = next.waypointIndex
		chainWarps = 0
		AutomationInput.activate()
		AutomationInput.keepHeldKeys = XclipsenIrcBridgeClient.instance?.config()?.waypointEtherwarpKeepHeldKeys ?: true
		HumanRotation.clear()
		setState(State.SELECT)
		LOGGER.debug("Etherwarp assist: target {} #{} at {},{},{}", next.groupName, next.waypointIndex + 1, next.x, next.y, next.z)
		// Start turning and switching in the tick of the key press instead of the next one.
		tickSelect(player)
	}

	fun onTick(client: Minecraft) {
		if (state == State.IDLE) return
		val player = client.player
		if (player == null || client.level == null) {
			finish("no player")
			return
		}
		stateTicks++
		when (state) {
			State.SELECT -> tickSelect(player)
			State.AIM -> tickAim(client, player)
			State.WAIT_LANDING -> tickWaitLanding(player)
			State.CHAIN_PAUSE -> tickChainPause(player)
			State.RESTORE -> tickRestore(player)
			State.IDLE -> Unit
		}
	}

	/** Per frame, before mouse turning: applies the eased rotation while aiming and until the click is sent. */
	fun onFrame() {
		if (!locksMouse()) return
		val player = Minecraft.getInstance().player ?: return
		HumanRotation.onFrame(player)
	}

	/** User mouse turning is ignored from the press until vanilla has sent the queued click. */
	fun locksMouse(): Boolean =
		state == State.SELECT || state == State.AIM || (state == State.WAIT_LANDING && AutomationInput.hasPendingClick()) ||
			(state == State.RESTORE && lookingBack)

	/** Netty thread: the server moved the player. */
	fun onServerTeleport() {
		if (state == State.WAIT_LANDING) serverTeleports++
	}

	fun onWorldChange() {
		if (state != State.IDLE) finish("world changed")
	}

	fun shutdown() {
		onWorldChange()
	}

	fun statusLine(): String {
		val current = target
		return "state=$state ticks=$stateTicks target=${current?.let { "${it.groupName}#${it.waypointIndex + 1} ${it.x},${it.y},${it.z}" } ?: "none"} " +
			"slot=${aotvSlot + 1} previous=${previousSlot + 1} aimValid=$aimValid attempts=$aimAttempts settle=$settledTicks/$settleTarget " +
			"sneak=${AutomationInput.sneak} teleports=$serverTeleports chain=$chaining warps=$chainWarps last=$lastResult"
	}

	private fun tickSelect(player: LocalPlayer) {
		if (!checkItem(player)) return
		if (stateTicks > SELECT_TIMEOUT_TICKS) {
			abort("could not switch to the Aspect of the Void.")
			return
		}
		// Sneak from the start: the server must have seen it before the click, and the aim uses the sneaking eye height.
		AutomationInput.sneak = true
		// Start turning right away while the slot switches, like a player who looks and scrolls at the same time.
		if (!aimValid && !startAim(player)) return
		if (!AutomationInput.selectHotbar(player, aotvSlot)) return
		setState(State.AIM)
	}

	private fun tickAim(client: Minecraft, player: LocalPlayer) {
		if (!checkItem(player)) return
		if (stateTicks > AIM_TIMEOUT_TICKS) {
			abort("timed out while aiming (menu open or kept moving?).")
			return
		}
		AutomationInput.sneak = true
		if (player.inventory.selectedSlot != aotvSlot) {
			AutomationInput.selectHotbar(player, aotvSlot)
			return
		}
		// Moving (falling, jumping) does not restart the turn: the click tick re-checks the warp from wherever the player
		// is then, so a warp in the air still goes off as long as the aim still hits the waypoint.
		if (!aimValid && !startAim(player)) return
		if (!HumanRotation.isSettledPrecise(player)) {
			settledTicks = 0
			followAim(player)
			return
		}
		if (++settledTicks < settleTarget) return
		// The server decides etherwarp vs. instant transmission by the sneak state it has seen.
		if (!player.lastSentInput.shift()) return
		if (client.gui.screen() != null || !AutomationInput.canClickThisTick()) return
		if (!validateCurrentAim(player)) {
			if (isMoving(player)) {
				// Falling or walking: a short correction onto the waypoint as seen from next tick's position, then click.
				if (++movingCorrections > MAX_MOVING_CORRECTIONS) {
					abort("the etherwarp would not land on the waypoint while moving.")
					return
				}
				correctAim(player)
				return
			}
			aimValid = false
			if (++aimAttempts >= MAX_AIM_ATTEMPTS) abort("the etherwarp would not land on the waypoint.")
			return
		}
		// An open fence gate, button or lever under the crosshair would take the click instead of the AOTV. Entities do not
		// count: the AOTV click ignores them ([AotvNoInteract]) and uses the block behind.
		WarpBlocks.useClickTaker(client.level, AotvNoInteract.effectiveHit(client.hitResult, player))?.let {
			abort("the crosshair is on an interactable block ($it).")
			return
		}
		val clicked = AutomationInput.clickUse(client) { hit ->
			WarpBlocks.useClickTaker(client.level, AotvNoInteract.effectiveHit(hit, Minecraft.getInstance().player))
		}
		if (!clicked) return
		lastResult = "clicked"
		serverTeleports = 0
		setState(State.WAIT_LANDING)
	}

	private fun tickWaitLanding(player: LocalPlayer) {
		// The camera stays on the aim until vanilla has consumed the click; then the mouse is free again.
		if (!AutomationInput.hasPendingClick() && HumanRotation.isActive) HumanRotation.clear()
		val landing = landingCell
		if (landing != EtherwarpRays.NONE && serverTeleports > 0 && landedOn(player, landing)) {
			target?.let(WaypointFeature::markEtherwarpReached)
			lastResult = "landed"
			chainWarps++
			if (chaining && continueChain()) return
			beginRestore(player, clicked = true)
			return
		}
		if (stateTicks > LANDING_TIMEOUT_TICKS) {
			lastResult = "no landing detected"
			feedback("Etherwarp: no landing on the waypoint detected.")
			beginRestore(player, clicked = true)
		}
	}

	/** After a landing in a chain: picks the next etherwarp waypoint right after this one and pauses before aiming. */
	private fun continueChain(): Boolean {
		val previous = target ?: return false
		val next = WaypointFeature.chainedEtherwarpTarget(previous, chainStart) ?: return false
		target = next
		targetCell = BlockPos.asLong(next.x, next.y, next.z)
		landingCell = EtherwarpRays.NONE
		aimSeed = random.nextLong().takeIf { it != 0L } ?: 1L
		aimValid = false
		aimAttempts = 0
		movingCorrections = 0
		settledTicks = 0
		val config = XclipsenIrcBridgeClient.instance?.config()
		settleTarget = 1 + (config?.waypointEtherwarpClickDelayTicks ?: DEFAULT_CLICK_DELAY_TICKS)
		// A short, slightly varying pause on each landing, like a player lining up the next warp.
		chainPauseTicks = (config?.waypointEtherwarpChainPauseTicks ?: DEFAULT_CHAIN_PAUSE_TICKS) + random.nextInt(2)
		HumanRotation.clear()
		setState(State.CHAIN_PAUSE)
		LOGGER.debug("Etherwarp chain: next {} #{}", next.groupName, next.waypointIndex + 1)
		return true
	}

	private fun tickChainPause(player: LocalPlayer) {
		AutomationInput.sneak = true
		if (stateTicks < chainPauseTicks) return
		setState(State.AIM)
		tickAim(Minecraft.getInstance(), player)
	}

	private fun stopChain(player: LocalPlayer?) {
		chaining = false
		when (state) {
			State.SELECT, State.AIM -> {
				lastResult = "chain stopped"
				HumanRotation.clear()
				feedback("Etherwarp stopped.", ChatFormatting.YELLOW)
				beginRestore(player, clicked = chainWarps > 0)
			}
			State.CHAIN_PAUSE -> {
				feedback("Etherwarp stopped.", ChatFormatting.YELLOW)
				beginRestore(player, clicked = true)
			}
			State.WAIT_LANDING -> feedback("Etherwarp chain stops after this warp.", ChatFormatting.YELLOW)
			else -> Unit
		}
	}

	private fun beginRestore(player: LocalPlayer? = null, clicked: Boolean = false) {
		// The chain is over; a key press while the slot or the camera goes back is not a chain stop.
		chaining = false
		AutomationInput.sneak = false
		val config = XclipsenIrcBridgeClient.instance?.config()
		slotRestored = false
		lookingBack = false
		// After a warp, optionally turn back to where the camera looked before the key press, as fast as the look there.
		if (clicked && player != null && config?.waypointEtherwarpLookBack == true) {
			HumanRotation.setTarget(
				player,
				startYaw,
				startPitch,
				durationMs = lookDurationRange(),
				overshoot = config.waypointEtherwarpOvershoot,
				snappy = true,
			)
			lookingBack = true
		}
		setState(State.RESTORE)
	}

	private fun tickRestore(player: LocalPlayer) {
		val timedOut = stateTicks > RESTORE_TIMEOUT_TICKS
		if (!slotRestored) {
			val slot = previousSlot
			val restore = XclipsenIrcBridgeClient.instance?.config()?.waypointEtherwarpRestoreSlot ?: true
			slotRestored = !restore || slot !in 0 until 9 || slot == aotvSlot || timedOut || AutomationInput.selectHotbar(player, slot)
		}
		if (lookingBack && (stateTicks > LOOK_BACK_TIMEOUT_TICKS || HumanRotation.isSettled(player))) {
			lookingBack = false
			HumanRotation.clear()
		}
		if (slotRestored && !lookingBack) finish(lastResult)
	}

	/** Computes the aim and starts the turn; aborts (false) when the waypoint cannot be reached from here. */
	private fun startAim(player: LocalPlayer): Boolean {
		val range = lookDurationRange()
		val expectedTicks = ceil((range.first + range.last) / 2.0 / TICK_MS).toInt() + settleTarget - 1
		if (!computeAim(player, if (isMoving(player)) expectedTicks else 0)) {
			abort("the waypoint is out of etherwarp range or not reachable from here.")
			return false
		}
		// Already looking at the waypoint (the warp would land there): no turn, warp as soon as the AOTV is held.
		if (validateCurrentAim(player)) {
			aimYaw = player.yRot
			aimPitch = player.xRot
			HumanRotation.hold(player)
			settledTicks = 0
			return true
		}
		HumanRotation.setTarget(
			player,
			aimYaw,
			aimPitch,
			durationMs = lookDurationRange(),
			overshoot = XclipsenIrcBridgeClient.instance?.config()?.waypointEtherwarpOvershoot ?: true,
			snappy = true,
		)
		settledTicks = 0
		// The turn time is drawn at random: aim again for the click tick it really gives.
		followAim(player)
		return true
	}

	/**
	 * Aims from the eye position predicted [ticksAhead] ticks from now (the click tick). The aim point is the middle of
	 * the visible part of the waypoint block, found by [EtherwarpRays.bestAimPoint].
	 */
	private fun computeAim(player: LocalPlayer, ticksAhead: Int): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = EtherwarpRays.levelCells(level)
		val range = AotvItems.etherwarpRange(player.inventory.getItem(aotvSlot))
		val eye = predictEye(player, ticksAhead)
		// A waypoint block under thin snow: the snow takes the warp.
		targetCell = EtherwarpRays.coverOf(cells, targetCell)
		val point = EtherwarpRays.bestAimPoint(cells, eye[0], eye[1], eye[2], targetCell, range, aimSeed) ?: return false
		aimPointX = point[0]
		aimPointY = point[1]
		aimPointZ = point[2]
		val rotation = EtherwarpRays.rotationTo(eye[0], eye[1], eye[2], aimPointX, aimPointY, aimPointZ)
		aimYaw = rotation[0]
		aimPitch = rotation[1]
		aimValid = true
		landingCell = EtherwarpRays.etherwarpLanding(cells, targetCell)
		return true
	}

	/** While the turn runs and the player moves, keeps it on the aim point as seen from the predicted click position. */
	private fun followAim(player: LocalPlayer) {
		if (!aimValid || !isMoving(player)) return
		val remaining = HumanRotation.remainingNanos()
		if (remaining == 0L) return
		val ticksAhead = ceil(remaining / (TICK_MS * 1_000_000.0)).toInt() + (settleTarget - 1).coerceAtLeast(0)
		val eye = predictEye(player, ticksAhead)
		val rotation = EtherwarpRays.rotationTo(eye[0], eye[1], eye[2], aimPointX, aimPointY, aimPointZ)
		if (HumanRotation.retarget(rotation[0], rotation[1])) {
			aimYaw = rotation[0]
			aimPitch = rotation[1]
		}
	}

	/** A quick (one tick) re-aim from next tick's predicted position after a moving click check missed. */
	private fun correctAim(player: LocalPlayer) {
		if (!computeAim(player, 1)) {
			abort("the waypoint is out of etherwarp range or not reachable from here.")
			return
		}
		HumanRotation.setTarget(player, aimYaw, aimPitch, durationMs = CORRECTION_MS, overshoot = false, snappy = true)
		settledTicks = 0
	}

	private fun isMoving(player: LocalPlayer): Boolean =
		!player.onGround() || player.deltaMovement.horizontalDistanceSqr() > MOVING_SPEED_SQUARED

	/**
	 * Sneaking eye position [ticks] ticks ahead: vanilla air physics (gravity 0.08, drag 0.98) stopping on the first
	 * block top below, horizontal speed kept while a movement key is held and slowing with air drag otherwise.
	 */
	private fun predictEye(player: LocalPlayer, ticks: Int): DoubleArray {
		var x = player.x
		var y = player.y
		var z = player.z
		val velocity = player.deltaMovement
		var vx = velocity.x
		var vy = if (player.onGround() && velocity.y <= 0.0) 0.0 else velocity.y
		var vz = velocity.z
		val holdsMovement = player.xxa != 0.0f || player.zza != 0.0f
		val level = player.level()
		val pos = BlockPos.MutableBlockPos()
		repeat(ticks.coerceIn(0, MAX_PREDICT_TICKS)) {
			x += vx
			z += vz
			var nextY = y + vy
			if (vy < 0.0) {
				// Land on the first collision top the feet pass this tick (single column under the player's centre).
				var blockY = kotlin.math.floor(y).toInt()
				val lowest = kotlin.math.floor(nextY).toInt()
				while (blockY >= lowest) {
					pos.set(kotlin.math.floor(x).toInt(), blockY, kotlin.math.floor(z).toInt())
					val shape = level.getBlockState(pos).getCollisionShape(level, pos)
					if (!shape.isEmpty) {
						val top = blockY + shape.max(net.minecraft.core.Direction.Axis.Y)
						if (top <= y + 1.0E-6 && top >= nextY) {
							nextY = top
							vy = 0.0
							break
						}
					}
					blockY--
				}
			}
			y = nextY
			vy = (vy - GRAVITY) * VERTICAL_DRAG
			if (!holdsMovement) {
				vx *= AIR_DRAG
				vz *= AIR_DRAG
			}
		}
		return doubleArrayOf(x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z)
	}

	/** Re-predicts the etherwarp from the exact current position and rotation on the click tick. */
	private fun validateCurrentAim(player: LocalPlayer): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = EtherwarpRays.levelCells(level)
		val range = AotvItems.etherwarpRange(player.inventory.getItem(aotvSlot))
		return EtherwarpRays.hitsClearly(
			cells, player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z, player.yRot, player.xRot, targetCell, range,
		)
	}

	private fun landedOn(player: LocalPlayer, feetCell: Long): Boolean =
		abs(player.x - (BlockPos.getX(feetCell) + 0.5)) < LANDING_TOLERANCE &&
			abs(player.z - (BlockPos.getZ(feetCell) + 0.5)) < LANDING_TOLERANCE &&
			abs(player.y - BlockPos.getY(feetCell)) < LANDING_Y_TOLERANCE

	private fun lookDurationRange(): IntRange {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val min = config?.waypointEtherwarpLookMinMs ?: DEFAULT_LOOK_MIN_MS
		val max = config?.waypointEtherwarpLookMaxMs ?: DEFAULT_LOOK_MAX_MS
		return min..max.coerceAtLeast(min)
	}

	/** The AOTV must still sit in its slot; otherwise the sequence stops without a click. */
	private fun checkItem(player: LocalPlayer): Boolean {
		if (AotvItems.hasEtherwarp(player.inventory.getItem(aotvSlot))) return true
		abort("the Aspect of the Void left its hotbar slot.")
		return false
	}

	private fun abort(reason: String) {
		lastResult = "aborted: $reason"
		feedback("Etherwarp canceled: $reason")
		// Swap back like after a warp; the camera and sneak are released right away (a chain that already warped may
		// still look back).
		HumanRotation.clear()
		beginRestore(Minecraft.getInstance().player, clicked = chainWarps > 0)
	}

	private fun finish(reason: String) {
		lastResult = reason
		AutomationInput.deactivate()
		HumanRotation.clear()
		target = null
		targetCell = EtherwarpRays.NONE
		landingCell = EtherwarpRays.NONE
		aimValid = false
		lookingBack = false
		chaining = false
		state = State.IDLE
		stateTicks = 0
	}

	private fun setState(next: State) {
		state = next
		stateTicks = 0
	}

	private fun feedback(message: String, color: ChatFormatting = ChatFormatting.RED) {
		Minecraft.getInstance().player?.sendSystemMessage(Component.literal(message).withStyle(color))
	}

	private const val DEFAULT_LOOK_MIN_MS = 90
	private const val DEFAULT_LOOK_MAX_MS = 150
	private const val DEFAULT_CLICK_DELAY_TICKS = 0
	private const val DEFAULT_CHAIN_PAUSE_TICKS = 2
	/** Quick re-aims allowed per warp while moving before giving up (the aim keeps missing from where you are). */
	private const val MAX_MOVING_CORRECTIONS = 6
	private const val SELECT_TIMEOUT_TICKS = 20
	/** Covers the longest configurable look plus settling; a menu kept open runs into it. */
	private const val AIM_TIMEOUT_TICKS = 60
	private const val LANDING_TIMEOUT_TICKS = 20
	private const val RESTORE_TIMEOUT_TICKS = 20
	/** Covers the slowest configurable turn (1500 ms) plus a correction. */
	private const val LOOK_BACK_TIMEOUT_TICKS = 40
	private const val MAX_AIM_ATTEMPTS = 3
	private const val TICK_MS = 50.0
	/** Quick re-aim after a moving click check missed: done well within one tick. */
	private val CORRECTION_MS = 25..40
	private const val MOVING_SPEED_SQUARED = 1.0E-4
	private const val MAX_PREDICT_TICKS = 40
	private const val GRAVITY = 0.08
	private const val VERTICAL_DRAG = 0.98
	private const val AIR_DRAG = 0.91
	private const val LANDING_TOLERANCE = 0.6
	private const val LANDING_Y_TOLERANCE = 1.0
}

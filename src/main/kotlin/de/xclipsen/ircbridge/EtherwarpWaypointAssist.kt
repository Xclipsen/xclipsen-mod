package de.xclipsen.ircbridge

import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import org.slf4j.LoggerFactory
import kotlin.math.abs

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
	private var aimFromX = 0.0
	private var aimFromY = 0.0
	private var aimFromZ = 0.0
	private var aimAttempts = 0
	private var settledTicks = 0
	private var settleTarget = 1
	private var lastResult = "none"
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
		if (state != State.IDLE) return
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
			HideonleafBot.stop("paused by the etherwarp waypoint keybind")
			feedback("Hideonleaf bot paused for the etherwarp; start it again when you want.", ChatFormatting.YELLOW)
		}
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
		settledTicks = 0
		val clickDelay = XclipsenIrcBridgeClient.instance?.config()?.waypointEtherwarpClickDelayTicks ?: DEFAULT_CLICK_DELAY_TICKS
		settleTarget = (clickDelay + random.nextInt(2)).coerceAtLeast(1)
		AutomationInput.activate()
		AutomationInput.keepHeldKeys = XclipsenIrcBridgeClient.instance?.config()?.waypointEtherwarpKeepHeldKeys ?: true
		HumanRotation.clear()
		setState(State.SELECT)
		LOGGER.debug("Etherwarp assist: target {} #{} at {},{},{}", next.groupName, next.waypointIndex + 1, next.x, next.y, next.z)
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
			"sneak=${AutomationInput.sneak} teleports=$serverTeleports last=$lastResult"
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
			return
		}
		if (++settledTicks < settleTarget) return
		// The server decides etherwarp vs. instant transmission by the sneak state it has seen.
		if (!player.lastSentInput.shift()) return
		if (client.gui.screen() != null || !AutomationInput.canClickThisTick()) return
		if (!validateCurrentAim(player)) {
			// After moving, aim again from the new position; standing still, a miss counts towards giving up.
			val moved = abs(player.x - aimFromX) > POSITION_EPSILON || abs(player.y - aimFromY) > POSITION_EPSILON ||
				abs(player.z - aimFromZ) > POSITION_EPSILON
			aimValid = false
			if (!moved && ++aimAttempts >= MAX_AIM_ATTEMPTS) abort("the etherwarp would not land on the waypoint.")
			return
		}
		if (!AutomationInput.clickUse(client)) return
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
			beginRestore(player, clicked = true)
			return
		}
		if (stateTicks > LANDING_TIMEOUT_TICKS) {
			lastResult = "no landing detected"
			feedback("Etherwarp: no landing on the waypoint detected.")
			beginRestore(player, clicked = true)
		}
	}

	private fun beginRestore(player: LocalPlayer? = null, clicked: Boolean = false) {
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
		if (!computeAim(player)) {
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
		return true
	}

	private fun computeAim(player: LocalPlayer): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = EtherwarpRays.levelCells(level)
		val range = AotvItems.etherwarpRange(player.inventory.getItem(aotvSlot))
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val aim = EtherwarpRays.bestAim(cells, player.x, eyeY, player.z, targetCell, range, aimSeed) ?: return false
		aimYaw = aim[0]
		aimPitch = aim[1]
		aimFromX = player.x
		aimFromY = player.y
		aimFromZ = player.z
		aimValid = true
		landingCell = EtherwarpRays.etherwarpLanding(cells, targetCell)
		return true
	}

	/** Re-predicts the etherwarp from the exact current position and rotation on the click tick. */
	private fun validateCurrentAim(player: LocalPlayer): Boolean {
		val level = Minecraft.getInstance().level ?: return false
		val cells = EtherwarpRays.levelCells(level)
		val range = AotvItems.etherwarpRange(player.inventory.getItem(aotvSlot))
		val direction = EtherwarpRays.look(player.yRot, player.xRot)
		val hit = EtherwarpRays.etherwarpTarget(
			cells, player.x, player.y + EtherwarpRays.SNEAK_EYE_HEIGHT, player.z,
			direction[0], direction[1], direction[2], range,
		)
		return hit == targetCell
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
		// Swap back like after a warp; the camera and sneak are released right away.
		HumanRotation.clear()
		beginRestore()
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
	private const val DEFAULT_CLICK_DELAY_TICKS = 1
	private const val SELECT_TIMEOUT_TICKS = 20
	/** Covers the longest configurable look plus settling; a menu kept open runs into it. */
	private const val AIM_TIMEOUT_TICKS = 60
	private const val LANDING_TIMEOUT_TICKS = 20
	private const val RESTORE_TIMEOUT_TICKS = 20
	/** Covers the slowest configurable turn (1500 ms) plus a correction. */
	private const val LOOK_BACK_TIMEOUT_TICKS = 40
	private const val MAX_AIM_ATTEMPTS = 3
	private const val POSITION_EPSILON = 0.05
	private const val LANDING_TOLERANCE = 0.6
	private const val LANDING_Y_TOLERANCE = 1.0
}

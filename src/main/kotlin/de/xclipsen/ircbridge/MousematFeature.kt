package de.xclipsen.ircbridge

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.AABB

object MousematFeature {
	private const val SNAP_MESSAGE = "Snapped to squeaky mousemat!"
	private const val WARP_MESSAGE = "Warping..."
	private const val BARN_TELEPORT_MESSAGE = "Teleported you to The Barn!"
	private const val PLOT_TELEPORT_PREFIX = "Teleported you to Plot - "
	private const val MAX_SERVER_MESSAGE_LENGTH = 128
	private const val GROUND_SUPPORT_TOLERANCE = 2.0 / 16.0
	private const val GROUND_PROBE_INSET = 1.0E-4
	private const val GROUND_PROBE_TOP_EPSILON = 1.0E-6
	/** Three seconds at 20 client ticks per second. */
	private const val HOTBAR_UNLOCK_GRACE_TICKS = 60
	/** Fifteen seconds after "Warping..." to cover server transfers, chunk loading and the first scoreboard read. */
	private const val WARP_RELOCK_WINDOW_TICKS = 300

	@Volatile
	private var mouseLocked = false

	@Volatile
	private var lastEvent = "none"

	@Volatile
	private var lastGroundSupported = false

	/** Why the last lock ended; shown in the dev status since unlocks no longer post to chat. */
	@Volatile
	private var lastUnlockReason = "none"
	private var lastHotbarSlot = -1
	private var lockedTicks = 0

	private var warpRelockTicks = 0
	private var warpArrived = false

	fun onIncomingGameMessage(message: Component, overlay: Boolean, source: String = "game") {
		if (overlay) return
		val normalized = message.string
			.filterNot(Char::isISOControl)
			.trim()
			.take(MAX_SERVER_MESSAGE_LENGTH)
		val event = when {
			normalized == SNAP_MESSAGE -> ServerEvent.MOUSEMAT_SNAP
			normalized == WARP_MESSAGE -> ServerEvent.WARP
			isGardenTeleportMessage(normalized) -> ServerEvent.GARDEN_TELEPORT
			else -> return
		}

		val client = Minecraft.getInstance()
		val handle = {
			when (event) {
				ServerEvent.MOUSEMAT_SNAP -> handleMousematSnap(client, source)
				ServerEvent.WARP -> handleWarp(source)
				ServerEvent.GARDEN_TELEPORT -> {
					clearWarpRelock()
					if (!unlock(UnlockReason.TELEPORT)) {
						lastEvent = "teleport-while-unlocked:$source"
					}
				}
			}
		}
		// The teleport packet that follows "Warping..." is already queued behind this message, so the warp must be pending right away.
		if (client.isSameThread) handle() else client.execute(handle)
	}

	/**
	 * Called on the network thread for every server position packet. The netty thread may read the teleport before the
	 * client thread has handled "Warping...", so the pending warp is only checked once the queued task runs after it.
	 */
	fun onServerTeleport() {
		Minecraft.getInstance().execute {
			if (warpRelockTicks > 0) warpArrived = true
		}
	}

	fun onTick(client: Minecraft) {
		if (warpRelockTicks > 0 && tickWarpRelock(client)) return
		if (!mouseLocked) return
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null) {
			reset("config-unavailable")
			return
		}
		if (!config.mousematModuleEnabled || !config.mousematAutoLockEnabled) {
			unlock(UnlockReason.DISABLED)
			return
		}
		if (!LocationTracker.isOnOwnGarden) {
			unlock(UnlockReason.LEFT_GARDEN)
			return
		}
		val player = client.player
		if (player == null) {
			reset("player-unavailable")
			return
		}
		lockedTicks++
		val hotbarSlot = player.inventory.selectedSlot
		val hotbarChanged = lastHotbarSlot >= 0 && hotbarSlot != lastHotbarSlot
		lastHotbarSlot = hotbarSlot
		// Switching back to the farming tool right after the snap must keep the lock, so early slot changes are absorbed.
		if (config.mousematUnlockOnHotbarChange && hotbarChanged && lockedTicks > HOTBAR_UNLOCK_GRACE_TICKS) {
			unlock(UnlockReason.HOTBAR_CHANGE)
			return
		}
		if (!hasGroundSupport(client, player)) {
			unlock(UnlockReason.AIRBORNE)
		}
	}

	fun shouldLockCamera(): Boolean = mouseLocked

	fun onConfigChanged(config: BridgeConfig) {
		if (!config.mousematModuleEnabled || !config.mousematAutoLockEnabled) clearWarpRelock()
		if (mouseLocked && (!config.mousematModuleEnabled || !config.mousematAutoLockEnabled)) {
			unlock(UnlockReason.DISABLED)
		}
	}

	fun onWorldChange() {
		reset("world-change")
		// A warp to another server swaps the level, which completes the teleport; the relock window stays open for the destination.
		if (warpRelockTicks > 0) warpArrived = true
	}

	fun onDisconnect() {
		clearWarpRelock()
		reset("disconnect")
	}

	fun statusLine(): String {
		val config = XclipsenIrcBridgeClient.instance?.config()
		val player = Minecraft.getInstance().player
		return "module=${config?.mousematModuleEnabled == true}, autoLock=${config?.mousematAutoLockEnabled == true}, " +
			"unlockOnHotbarChange=${config?.mousematUnlockOnHotbarChange == true}, hotbarSlot=${player?.inventory?.selectedSlot?.plus(1)}, " +
			"hotbarGraceTicksLeft=${if (mouseLocked) (HOTBAR_UNLOCK_GRACE_TICKS - lockedTicks).coerceAtLeast(0) else 0}, " +
			"locked=$mouseLocked, ownGarden=${LocationTracker.isOnOwnGarden}, island=${LocationTracker.currentIsland}, " +
			"onGround=${player?.onGround() == true}, groundSupported=$lastGroundSupported, inWater=${player?.isInWater == true}, " +
			"warpRelockTicksLeft=$warpRelockTicks, warpArrived=$warpArrived, lastUnlockReason=$lastUnlockReason, lastEvent=$lastEvent"
	}

	private fun handleMousematSnap(client: Minecraft, source: String) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null || !config.mousematModuleEnabled || !config.mousematAutoLockEnabled) {
			lastEvent = "snap-ignored-disabled:$source"
			return
		}
		if (!LocationTracker.isOnOwnGarden) {
			lastEvent = "snap-ignored-outside-own-garden:$source"
			return
		}
		val player = client.player
		if (player == null || !hasGroundSupport(client, player)) {
			lastEvent = "snap-ignored-airborne:$source"
			return
		}
		if (mouseLocked) {
			lastEvent = "snap-already-locked:$source"
			return
		}

		lock(player)
		lastEvent = "locked-by-snap:$source"
	}

	private fun handleWarp(source: String) {
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null || !config.mousematModuleEnabled || !config.mousematAutoLockEnabled) {
			lastEvent = "warp-ignored-disabled:$source"
			return
		}
		// An active lock is kept through the warp; whether it ends locked is decided once the warp has landed.
		warpRelockTicks = WARP_RELOCK_WINDOW_TICKS
		warpArrived = false
		lastEvent = "warp-pending:$source"
	}

	/** Returns true while a landed warp is still settling, so the regular unlock checks wait for chunks and location data. */
	private fun tickWarpRelock(client: Minecraft): Boolean {
		if (--warpRelockTicks <= 0) {
			clearWarpRelock()
			lastEvent = "warp-relock-timeout"
			return false
		}
		if (!warpArrived) return false
		val config = XclipsenIrcBridgeClient.instance?.config()
		if (config == null || !config.mousematModuleEnabled || !config.mousematAutoLockEnabled) {
			clearWarpRelock()
			return false
		}
		// Guest Gardens are only recognizable after the scoreboard title has been read on the destination.
		val island = LocationTracker.currentIsland
		if (LocationTracker.scoreboardTitle.isBlank() || island == IslandType.NONE || island == IslandType.UNKNOWN) return true
		if (!LocationTracker.isOnOwnGarden) {
			clearWarpRelock()
			lastEvent = "warp-ignored-outside-own-garden"
			return false
		}
		val player = client.player ?: return true
		if (!hasGroundSupport(client, player)) return true

		clearWarpRelock()
		val wasLocked = mouseLocked
		lock(player)
		lastEvent = if (wasLocked) "kept-after-warp" else "locked-by-warp"
		return false
	}

	private fun lock(player: net.minecraft.client.player.LocalPlayer) {
		lastHotbarSlot = player.inventory.selectedSlot
		lockedTicks = 0
		mouseLocked = true
	}

	private fun clearWarpRelock() {
		warpRelockTicks = 0
		warpArrived = false
	}

	private fun unlock(reason: UnlockReason): Boolean {
		if (!mouseLocked) return false
		mouseLocked = false
		lastHotbarSlot = -1
		lockedTicks = 0
		lastEvent = "unlocked-${reason.diagnosticName}"
		lastUnlockReason = reason.diagnosticName
		return true
	}

	private fun reset(reason: String) {
		mouseLocked = false
		lastGroundSupported = false
		lastHotbarSlot = -1
		lockedTicks = 0
		lastEvent = reason
	}

	private fun hasGroundSupport(client: Minecraft, player: net.minecraft.client.player.LocalPlayer): Boolean {
		if (player.onGround()) {
			lastGroundSupported = true
			return true
		}
		val level = client.level
		if (level == null) {
			lastGroundSupported = false
			return false
		}
		val bounds = player.boundingBox
		val supportProbe = AABB(
			bounds.minX + GROUND_PROBE_INSET,
			bounds.minY - GROUND_SUPPORT_TOLERANCE,
			bounds.minZ + GROUND_PROBE_INSET,
			bounds.maxX - GROUND_PROBE_INSET,
			bounds.minY + GROUND_PROBE_TOP_EPSILON,
			bounds.maxZ - GROUND_PROBE_INSET,
		)
		lastGroundSupported = level.findSupportingBlock(player, supportProbe).isPresent
		return lastGroundSupported
	}

	private fun isGardenTeleportMessage(message: String): Boolean =
		message == BARN_TELEPORT_MESSAGE ||
			(message.startsWith(PLOT_TELEPORT_PREFIX) && message.endsWith('!'))

	private enum class ServerEvent {
		MOUSEMAT_SNAP,
		WARP,
		GARDEN_TELEPORT,
	}

	private enum class UnlockReason(val diagnosticName: String) {
		AIRBORNE("airborne"),
		TELEPORT("teleport"),
		HOTBAR_CHANGE("hotbar-change"),
		LEFT_GARDEN("left-garden"),
		DISABLED("disabled"),
	}
}

/** Replaces the former lock/unlock chat lines: plain text that is visible only while the camera is locked. */
object MousematLockHudElement : XclipsenHudElement(
	id = "mousemat_lock",
	displayName = "Mousemat Lock",
) {
	private const val TEXT = "Mousemat: Locked"

	override fun isEnabled(config: BridgeConfig): Boolean =
		config.mousematModuleEnabled && config.mousematAutoLockEnabled

	override fun shouldDraw(config: BridgeConfig): Boolean =
		isEnabled(config) && MousematFeature.shouldLockCamera()

	override fun defaultX(context: GuiGraphicsExtractor): Float = ((context.guiWidth() - width) / 2f).coerceAtLeast(0f)

	override fun defaultY(context: GuiGraphicsExtractor): Float = context.guiHeight() / 2f + 12f

	override fun draw(context: GuiGraphicsExtractor, example: Boolean): Tuple<Float, Float> {
		val font = Minecraft.getInstance().font
		context.text(font, TEXT, 0, 0, XclipsenUiTokens.TEXT_PRIMARY, true)
		return font.width(TEXT).toFloat() to font.lineHeight.toFloat()
	}
}

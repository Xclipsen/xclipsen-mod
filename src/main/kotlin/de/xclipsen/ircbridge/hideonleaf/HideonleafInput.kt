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
import kotlin.math.hypot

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
 * Smooth camera rotation applied once per frame: eased tween with an angle-dependent duration. Yaw stays continuous
 * (the target is unwrapped relative to the current yaw) so the sent rotation never jumps by 360°.
 */
internal object HideonleafRotation {
	private var active = false
	private var startYaw = 0.0f
	private var startPitch = 0.0f
	var targetYaw = 0.0f
		private set
	var targetPitch = 0.0f
		private set
	private var startNs = 0L
	private var durationNs = 1L
	private var tracking = false

	val isActive: Boolean
		get() = active

	/** Starts (or retargets) a tween to the absolute [yaw]/[pitch]; [track] uses short ease-out moves for moving aims. */
	fun setTarget(player: LocalPlayer, yaw: Float, pitch: Float, track: Boolean = false) {
		val currentYaw = player.yRot
		val currentPitch = player.xRot
		val unwrappedYaw = currentYaw + Mth.wrapDegrees(yaw - currentYaw)
		val clampedPitch = pitch.coerceIn(-90.0f, 90.0f)
		if (active && abs(unwrappedYaw - targetYaw) < 0.001f && abs(clampedPitch - targetPitch) < 0.001f) return
		val angle = hypot((unwrappedYaw - currentYaw).toDouble(), (clampedPitch - currentPitch).toDouble())
		val durationMs = if (track) {
			(50.0 + angle * 1.2).coerceIn(50.0, 160.0)
		} else {
			// Short enough that aim + 2 settled ticks + click stay well under half a second per hop.
			(70.0 + angle * 1.0).coerceIn(70.0, 220.0)
		}
		startYaw = currentYaw
		startPitch = currentPitch
		targetYaw = unwrappedYaw
		targetPitch = clampedPitch
		startNs = System.nanoTime()
		durationNs = (durationMs * 1_000_000.0).toLong()
		tracking = track
		active = true
	}

	fun clear() {
		active = false
	}

	/** True when the tween has finished and the player looks exactly at the target. */
	fun isSettled(player: LocalPlayer): Boolean =
		active && System.nanoTime() - startNs >= durationNs && player.yRot == targetYaw && player.xRot == targetPitch

	fun onFrame(player: LocalPlayer) {
		if (!active) return
		val progress = ((System.nanoTime() - startNs).toDouble() / durationNs).coerceIn(0.0, 1.0)
		val eased = if (tracking) {
			1.0 - (1.0 - progress) * (1.0 - progress) * (1.0 - progress)
		} else if (progress < 0.5) {
			4.0 * progress * progress * progress
		} else {
			1.0 - Math.pow(-2.0 * progress + 2.0, 3.0) / 2.0
		}
		val yaw = if (progress >= 1.0) targetYaw else (startYaw + (targetYaw - startYaw) * eased).toFloat()
		val pitch = if (progress >= 1.0) targetPitch else (startPitch + (targetPitch - startPitch) * eased).toFloat()
		val deltaYaw = yaw - player.yRot
		val deltaPitch = pitch - player.xRot
		if (deltaYaw == 0.0f && deltaPitch == 0.0f) return
		player.setYRot(yaw)
		player.setXRot(pitch)
		// Like Entity.turn: shift the previous rotation too, so frame interpolation does not snap back.
		player.yRotO += deltaYaw
		player.xRotO += deltaPitch
	}
}

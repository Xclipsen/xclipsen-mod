package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer

/**
 * The bot's genuine client inputs: KeyMapping isDown overrides for movement. Use clicks and hotbar keys go through the
 * shared [AutomationInput], which the bot activates while it runs. Every override returns -1 (vanilla) otherwise.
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

	/**
	 * [de.xclipsen.ircbridge.HotbarSwapGuard] tick of the last queued AOTV click ([clickAotv]), or -1. Bullet returns
	 * are use clicks too but never teleport, so they do not count for the unexpected-teleport guard.
	 */
	var lastAotvClickTick = -1L
		private set

	fun activate() {
		releaseMovement()
		AutomationInput.activate()
		lastAotvClickTick = -1L
		active = true
	}

	fun deactivate() {
		releaseMovement()
		AutomationInput.deactivate()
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
	fun clickUse(client: Minecraft): Boolean = AutomationInput.clickUse(client)

	/** [clickUse] with the AOTV held (etherwarp or instant transmission): also marks [lastAotvClickTick]. */
	fun clickAotv(client: Minecraft): Boolean {
		if (!AutomationInput.clickUse(client)) return false
		lastAotvClickTick = AutomationInput.lastUseClickTick
		return true
	}

	/** Presses hotbar key [slot] once. At most one slot change per tick and never in a tick with a use click. */
	fun selectHotbar(player: LocalPlayer, slot: Int): Boolean = AutomationInput.selectHotbar(player, slot)

	/** A use click may be queued once the held slot has been stable and sent for at least one full tick. */
	fun canClickThisTick(): Boolean = AutomationInput.canClickThisTick()

	fun hasPendingClick(): Boolean = AutomationInput.hasPendingClick()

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

	private fun Boolean.toOverride(): Int = if (this) 1 else 0
}

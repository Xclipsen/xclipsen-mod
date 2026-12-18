package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft

/**
 * A bot's genuine movement inputs: KeyMapping isDown overrides for the movement keys, sneak and sprint, which the
 * travel executor and the bot's own states press. Use clicks and hotbar keys go through the shared [AutomationInput],
 * which [activate] activates as well. Every override returns -1 (vanilla) while inactive. One bot owns it at a time
 * ([de.xclipsen.ircbridge.automation.AutomationControl]); its owner hook returns [overrideIsDown].
 */
internal object MovementInput {
	var active = false
		private set
	var forward = false
	var back = false
	var left = false
	var right = false
	var jump = false
	var sneak = false
	var sprint = false

	fun activate() {
		releaseMovement()
		AutomationInput.activate()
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
			mapping === options.keyUse -> AutomationInput.useKeyDown().toOverride()
			mapping === options.keyAttack -> 0
			else -> -1
		}
	}

	private fun Boolean.toOverride(): Int = if (this) 1 else 0
}

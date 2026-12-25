package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.mixin.KeyMappingAccessor
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft

/**
 * Movement keys of a bot that walks (the commission walker): while [active], the vanilla movement key mappings read as
 * these fields (KeyMappingMixin, after the Hideonleaf bot's own inputs and before [AutomationInput]), so vanilla moves the
 * player and sends its own movement packets; nothing is spoofed. Sneak stays with [AutomationInput]. Inactive, every
 * override returns -1 (the real keys). The Hideonleaf bot keeps its own movement inputs (HideonleafInput).
 */
internal object WalkKeys {
	var active = false
		private set
	var forward = false
	var back = false
	var left = false
	var right = false
	var jump = false
	var sprint = false

	fun activate() {
		release()
		active = true
	}

	fun deactivate() {
		release()
		active = false
	}

	fun release() {
		forward = false
		back = false
		left = false
		right = false
		jump = false
		sprint = false
	}

	val anyMovement: Boolean get() = forward || back || left || right || jump

	/**
	 * The player holds one of their own movement keys (forward, back, strafe, jump), read from the keys' real state, not
	 * from the overrides above: the walker yields to it.
	 */
	fun playerPressing(): Boolean {
		val options = Minecraft.getInstance().options
		return rawDown(options.keyUp) || rawDown(options.keyDown) || rawDown(options.keyLeft) || rawDown(options.keyRight) || rawDown(options.keyJump)
	}

	private fun rawDown(mapping: KeyMapping): Boolean = (mapping as KeyMappingAccessor).xclipsenRawDown()

	fun overrideIsDown(mapping: KeyMapping): Int {
		if (!active) return -1
		val options = Minecraft.getInstance().options
		return when {
			mapping === options.keyUp -> forward.toOverride()
			mapping === options.keyDown -> back.toOverride()
			mapping === options.keyLeft -> left.toOverride()
			mapping === options.keyRight -> right.toOverride()
			mapping === options.keyJump -> jump.toOverride()
			mapping === options.keySprint -> sprint.toOverride()
			else -> -1
		}
	}

	private fun Boolean.toOverride(): Int = if (this) 1 else 0
}

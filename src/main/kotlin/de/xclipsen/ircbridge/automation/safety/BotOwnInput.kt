package de.xclipsen.ircbridge.automation.safety

import com.mojang.blaze3d.platform.InputConstants
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.minecraft.client.Minecraft
import net.minecraft.client.input.KeyEvent

/**
 * The player's own presses, from the keyboard and mouse handlers: real hardware only (a bot's inputs go through
 * `KeyMapping` and never pass here). Walking, sneaking, sprinting and jumping do not count, they open no menu. A bot that
 * opts in treats a server menu that opens right after one as the player's own ([BotScreenPolicy.isOwnMenu]): a quiet
 * stop instead of a failsafe. Client thread.
 */
internal object BotOwnInput {
	@Volatile
	private var lastPressMs = 0L

	/** A key press ([action] [InputConstants.PRESS]) of [input]; movement keys are left out. */
	fun onKey(input: KeyEvent, action: Int) {
		if (action != InputConstants.PRESS) return
		val key = InputConstants.getKey(input)
		val options = Minecraft.getInstance().options
		val movement = listOf(options.keyUp, options.keyDown, options.keyLeft, options.keyRight, options.keyJump, options.keyShift, options.keySprint)
		if (movement.any { KeyMappingHelper.getBoundKeyOf(it) == key }) return
		lastPressMs = System.currentTimeMillis()
	}

	/** A mouse button press ([action] [InputConstants.PRESS]). */
	fun onMouseButton(action: Int) {
		if (action == InputConstants.PRESS) lastPressMs = System.currentTimeMillis()
	}

	/** Milliseconds since the player's last own press, or [Long.MAX_VALUE] before the first one. */
	fun msSincePress(): Long = if (lastPressMs == 0L) Long.MAX_VALUE else System.currentTimeMillis() - lastPressMs
}

package de.xclipsen.ircbridge.mixin

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.AmethystInputFix
import de.xclipsen.ircbridge.MousematFarmingKeybinds
import de.xclipsen.ircbridge.ProfilesFeature
import de.xclipsen.ircbridge.automation.safety.BotOwnInput
import net.minecraft.client.Minecraft
import net.minecraft.client.KeyboardHandler
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(KeyboardHandler::class)
abstract class KeyboardHandlerMixin {
	@Inject(
		method = ["keyPress(JILnet/minecraft/client/input/KeyEvent;)V"],
		at = [At("HEAD")],
		cancellable = true,
	)
	private fun xclipsenHandleProfileKey(window: Long, action: Int, input: KeyEvent, ci: CallbackInfo) {
		if (window != Minecraft.getInstance().window.handle()) return
		if (action == InputConstants.PRESS && ProfilesFeature.onKeyPress(input)) {
			ci.cancel()
			return
		}
		// Every press, repeat and release is seen here, also while a screen is open, so held farming keys survive menus.
		MousematFarmingKeybinds.onKeyEvent(input, action)
		BotOwnInput.onKey(input, action)
	}

	@Inject(method = ["charTyped(JLnet/minecraft/client/input/CharacterEvent;)V"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenDropAmethystDuplicateChar(window: Long, event: CharacterEvent, ci: CallbackInfo) {
		if (AmethystInputFix.isDuplicateChar(event.codepoint())) ci.cancel()
	}
}

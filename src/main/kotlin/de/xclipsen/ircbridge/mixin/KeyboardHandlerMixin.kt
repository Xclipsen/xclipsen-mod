package de.xclipsen.ircbridge.mixin

import com.mojang.blaze3d.platform.InputConstants
import de.xclipsen.ircbridge.ProfilesFeature
import net.minecraft.client.Minecraft
import net.minecraft.client.KeyboardHandler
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
		if (window == Minecraft.getInstance().window.handle() && action == InputConstants.PRESS && ProfilesFeature.onKeyPress(input)) {
			ci.cancel()
		}
	}
}

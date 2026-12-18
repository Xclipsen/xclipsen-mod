package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import net.minecraft.client.KeyboardHandler
import net.minecraft.client.Minecraft
import net.minecraft.client.input.KeyEvent
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Freecam box picker: routes key presses to the picker while it is open (fly, confirm, cancel, air mode) and swallows
 * every other game key. order = 900 runs this before the other HEAD handlers (Profiles keybinds, Farming Keybinds), so a
 * swallowed press triggers none of them.
 */
@Mixin(KeyboardHandler::class)
abstract class FreecamKeyboardHandlerMixin {
	@Inject(method = ["keyPress(JILnet/minecraft/client/input/KeyEvent;)V"], at = [At("HEAD")], cancellable = true, order = 900)
	private fun xclipsenFreecamKey(window: Long, action: Int, event: KeyEvent, ci: CallbackInfo) {
		if (window != Minecraft.getInstance().window.handle()) return
		if (FreecamBoxPicker.onKey(action, event)) ci.cancel()
	}
}

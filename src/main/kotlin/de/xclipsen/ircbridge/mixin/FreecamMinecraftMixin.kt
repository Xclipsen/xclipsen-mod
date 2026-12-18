package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import net.minecraft.client.Minecraft
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Freecam box picker: while it is open, no key mapping acts in game (attack, use, pick, drop, swap, hotbar, inventory,
 * perspective). The picker runs the few it keeps (chat, command, hide HUD) and drops every queued click.
 */
@Mixin(Minecraft::class)
abstract class FreecamMinecraftMixin {
	@Inject(method = ["handleKeybinds()V"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenFreecamKeybinds(ci: CallbackInfo) {
		if (FreecamBoxPicker.onHandleKeybinds()) ci.cancel()
	}
}

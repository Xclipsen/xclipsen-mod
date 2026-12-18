package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import net.minecraft.client.player.LocalPlayer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Freecam box picker: the player gets no movement, jump or auto-jump input while the camera flies elsewhere. */
@Mixin(LocalPlayer::class)
abstract class FreecamLocalPlayerMixin {
	@Inject(
		method = ["aiStep()V"],
		at = [At(value = "INVOKE", target = "Lnet/minecraft/client/player/ClientInput;tick()V", shift = At.Shift.AFTER)],
	)
	private fun xclipsenFreecamHoldInput(ci: CallbackInfo) {
		FreecamBoxPicker.holdPlayerInput((this as Any) as LocalPlayer)
	}
}

package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import net.minecraft.client.renderer.GameRenderer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Freecam box picker: no first-person hand and held item in front of a camera that is not at the player. */
@Mixin(GameRenderer::class)
abstract class FreecamGameRendererMixin {
	@Inject(method = ["renderItemInHand"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenFreecamHideHand(ci: CallbackInfo) {
		if (FreecamBoxPicker.hidesHand()) ci.cancel()
	}
}

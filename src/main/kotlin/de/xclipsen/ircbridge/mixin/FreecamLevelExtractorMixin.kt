package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import net.minecraft.client.Camera
import net.minecraft.client.renderer.extract.LevelExtractor
import net.minecraft.client.renderer.state.level.LevelRenderState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Freecam box picker: hides vanilla's block outline, which follows the player's crosshair, not the freecam's target. */
@Mixin(LevelExtractor::class)
abstract class FreecamLevelExtractorMixin {
	@Inject(
		method = ["extractBlockOutline(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V"],
		at = [At("RETURN")],
	)
	private fun xclipsenFreecamHideOutline(camera: Camera, levelRenderState: LevelRenderState, ci: CallbackInfo) {
		if (FreecamBoxPicker.active) levelRenderState.blockOutlineRenderState = null
	}
}

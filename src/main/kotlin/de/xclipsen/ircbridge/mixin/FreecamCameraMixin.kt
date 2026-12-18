package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import net.minecraft.client.Camera
import net.minecraft.client.DeltaTracker
import net.minecraft.client.renderer.state.level.CameraRenderState
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Freecam box picker: the camera follows the freecam instead of the player while the picker is open. */
@Mixin(Camera::class)
abstract class FreecamCameraMixin {
	// Camera.update places the camera here every frame, before the cull frustum is prepared from its position.
	@Inject(method = ["alignWithEntity(F)V"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenFreecamPlaceCamera(partialTicks: Float, ci: CallbackInfo) {
		if (FreecamBoxPicker.applyCamera((this as Any) as Camera, partialTicks)) ci.cancel()
	}

	@Inject(
		method = ["extractRenderState(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/DeltaTracker;)V"],
		at = [At("RETURN")],
	)
	private fun xclipsenFreecamRenderState(cameraState: CameraRenderState, deltaTracker: DeltaTracker, ci: CallbackInfo) {
		FreecamBoxPicker.adjustCameraRenderState((this as Any) as Camera, cameraState)
	}
}

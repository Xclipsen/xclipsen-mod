package de.xclipsen.testmod.mixin

import de.xclipsen.testmod.AutoTest
import de.xclipsen.testmod.MobRun
import de.xclipsen.testmod.SimVideo
import de.xclipsen.testmod.TravelTrips
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * The travel, mining and mob measurements draw nothing: software rendering in the tunnels runs at about 5 fps, so four ticks pass in one
 * go and the camera (which turns in real time) is far behind them. A short wait stands in for the frame instead. With pictures
 * the frame is drawn, and the run's clock goes on by one of 60 per second all the same.
 * [SimVideo] is the opposite: it draws a recorded trip and saves the pictures.
 */
@Mixin(Minecraft::class)
abstract class MinecraftRenderFrameMixin {
	@Inject(method = ["renderFrame"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenSkipFrame(advanceGameTime: Boolean, info: CallbackInfo) {
		if (!SimVideo.beforeFrame()) return info.cancel()
		if (TravelTrips.drawsNothing || AutoTest.minesUndrawn || MobRun.drawsNothing) info.cancel()
		TravelTrips.onFrame()
		AutoTest.onMiningFrame()
		MobRun.onFrame()
	}

	@Inject(method = ["tick"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenSkipTick(info: CallbackInfo) {
		if (SimVideo.skipsTick()) info.cancel()
	}

	@Inject(method = ["renderFrame"], at = [At("TAIL")])
	private fun xclipsenSaveFrame(advanceGameTime: Boolean, info: CallbackInfo) = SimVideo.afterFrame()
}

/** The light of every new chunk waits for the next frame (20 KB each): without frames it would fill the memory. */
@Mixin(ClientLevel::class)
abstract class ClientLevelSkipLightMixin {
	@Inject(method = ["queueLightUpdate"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenSkipLight(update: Runnable, info: CallbackInfo) {
		if (TravelTrips.drawsNothing || AutoTest.minesUndrawn || MobRun.drawsNothing) info.cancel()
	}
}

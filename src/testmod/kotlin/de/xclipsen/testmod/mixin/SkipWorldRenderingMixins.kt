package de.xclipsen.testmod.mixin

import com.mojang.renderpearl.api.device.GpuSurface
import de.xclipsen.testmod.AutoTest
import de.xclipsen.testmod.SimVideo
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.GameRenderer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyVariable
import org.spongepowered.asm.mixin.injection.Redirect
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Unattended runs need no picture ([AutoTest.skipsWorldRendering]), and software rendering of the world takes 100 to 300 ms
 * a frame. Vanilla already knows frames without a level (`renderLevel` of [GameRenderer.extract]: no world, no HUD); this
 * asks for one. Everything the bot sees per frame runs before that in `Minecraft.runTick`/`renderFrame` and stays as it is:
 * packets, client ticks, `MouseHandler.handleAccumulatedMovement`, the camera update and the crosshair pick.
 */
@Mixin(GameRenderer::class)
abstract class GameRendererSkipLevelMixin {
	@ModifyVariable(method = ["extract"], at = [At("HEAD")], argsOnly = true)
	private fun xclipsenSimSkipLevel(renderLevel: Boolean): Boolean = renderLevel && !AutoTest.skipsWorldRendering
}

/** The empty picture is not shown either, nor the ones [SimVideo] saves: without an acquired texture vanilla skips the copy to the window and its present. */
@Mixin(Minecraft::class)
abstract class MinecraftSkipPresentMixin {
	@Redirect(method = ["renderFrame"], at = [At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuSurface;acquireNextTexture()V")])
	private fun xclipsenSimSkipPresent(surface: GpuSurface) {
		if (!AutoTest.skipsWorldRendering && !SimVideo.running) surface.acquireNextTexture()
	}
}

/** Nor particles and sounds of the blocks around the player. */
@Mixin(ClientLevel::class)
abstract class ClientLevelSkipAnimationMixin {
	@Inject(method = ["animateTick"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenSimSkipAnimation(x: Int, y: Int, z: Int, info: CallbackInfo) {
		if (AutoTest.skipsWorldRendering) info.cancel()
	}
}

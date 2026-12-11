package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import net.minecraft.client.Minecraft
import net.minecraft.client.MouseHandler
import net.minecraft.client.input.MouseButtonInfo
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Freecam box picker: mouse look turns the freecam instead of the player, clicks pick corners instead of attacking or
 * using, and the wheel changes the camera speed instead of the hotbar slot. order = 900 runs these before the other
 * HEAD handlers of the same methods, so a swallowed press reaches no other feature.
 */
@Mixin(MouseHandler::class)
abstract class FreecamMouseHandlerMixin {
	@Inject(method = ["turnPlayer(D)V"], at = [At("HEAD")], cancellable = true, order = 900)
	private fun xclipsenFreecamTurn(mouseDelta: Double, ci: CallbackInfo) {
		val accessor = (this as Any) as FreecamMouseHandlerAccessor
		if (FreecamBoxPicker.onMouseTurn(accessor.xclipsenAccumulatedDX(), accessor.xclipsenAccumulatedDY(), mouseDelta)) ci.cancel()
	}

	@Inject(method = ["onButton(JLnet/minecraft/client/input/MouseButtonInfo;I)V"], at = [At("HEAD")], cancellable = true, order = 900)
	private fun xclipsenFreecamButton(window: Long, buttonInfo: MouseButtonInfo, action: Int, ci: CallbackInfo) {
		if (window != Minecraft.getInstance().window.handle()) return
		if (FreecamBoxPicker.onMouseButton(buttonInfo.button(), action)) ci.cancel()
	}

	@Inject(method = ["onScroll(JDD)V"], at = [At("HEAD")], cancellable = true, order = 900)
	private fun xclipsenFreecamScroll(window: Long, xOffset: Double, yOffset: Double, ci: CallbackInfo) {
		if (window != Minecraft.getInstance().window.handle()) return
		if (FreecamBoxPicker.onScroll(xOffset, yOffset)) ci.cancel()
	}
}

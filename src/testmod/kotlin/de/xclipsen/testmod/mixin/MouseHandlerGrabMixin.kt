package de.xclipsen.testmod.mixin

import de.xclipsen.testmod.AutoTest
import net.minecraft.client.MouseHandler
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/**
 * Headless auto runs never grab the mouse (the window has no focus), and vanilla only keeps digging while it is
 * grabbed (`Minecraft.continueAttack`). The mining auto test reports it as grabbed so a held attack key mines.
 */
@Mixin(MouseHandler::class)
abstract class MouseHandlerGrabMixin {
	@Inject(method = ["isMouseGrabbed"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenSimMouseGrabbed(cir: CallbackInfoReturnable<Boolean>) {
		if (AutoTest.forcesMouseGrab) cir.returnValue = true
	}
}

package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.MousematFeature
import net.minecraft.client.MouseHandler
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.ModifyArgs
import org.spongepowered.asm.mixin.injection.invoke.arg.Args

@Mixin(MouseHandler::class)
abstract class MouseHandlerMixin {
	@ModifyArgs(
		method = ["turnPlayer"],
		at = At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V",
		),
	)
	private fun xclipsenLockMouseRotation(args: Args) {
		if (!MousematFeature.shouldLockCamera()) return
		args.set(0, 0.0)
		args.set(1, 0.0)
	}
}

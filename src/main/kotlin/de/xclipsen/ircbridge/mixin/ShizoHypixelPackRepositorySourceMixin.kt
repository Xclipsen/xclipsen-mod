package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.ShizoPackCompatibilityFeature
import net.minecraft.server.packs.repository.Pack
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Pseudo
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo
import java.util.function.Consumer

@Pseudo
@Mixin(
	targets = ["shizo.module.impl.render.esp.visual.HypixelPackLoader\$HypixelPackRepositorySource"],
	remap = false,
)
abstract class ShizoHypixelPackRepositorySourceMixin {
	@Inject(
		method = ["loadPacks"],
		at = [At("HEAD")],
		cancellable = true,
		remap = false,
		require = 0,
	)
	private fun suppressDuplicateHypixelPack(onLoad: Consumer<Pack>, callback: CallbackInfo) {
		if (ShizoPackCompatibilityFeature.shouldSuppressShizoPack()) {
			callback.cancel()
		}
	}
}

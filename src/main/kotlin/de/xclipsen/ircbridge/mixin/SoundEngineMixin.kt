package de.xclipsen.ircbridge.mixin

import com.llamalad7.mixinextras.injector.ModifyExpressionValue
import com.llamalad7.mixinextras.injector.ModifyReturnValue
import com.llamalad7.mixinextras.sugar.Local
import de.xclipsen.ircbridge.effects.SoundManagerFeature
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.SoundEngine
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At

/** Applies the Sound Manager's levels after Minecraft clamped the volume and applied the channel sliders. */
@Mixin(SoundEngine::class)
abstract class SoundEngineMixin {
	/** A sound starts; at 0 the engine skips it as it does with a muted channel. */
	@ModifyExpressionValue(
		method = ["play(Lnet/minecraft/client/resources/sounds/SoundInstance;)Lnet/minecraft/client/sounds/SoundEngine\$PlayResult;"],
		at = [At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/SoundEngine;calculateVolume(FLnet/minecraft/sounds/SoundSource;)F")],
	)
	private fun xclipsenStartVolume(volume: Float, @Local(argsOnly = true) instance: SoundInstance): Float = SoundManagerFeature.adjust(instance, volume)

	/** A running sound ticks, or a volume slider moved. */
	@ModifyReturnValue(
		method = ["calculateVolume(Lnet/minecraft/client/resources/sounds/SoundInstance;)F"],
		at = [At("RETURN")],
	)
	private fun xclipsenRunningVolume(volume: Float, @Local(argsOnly = true) instance: SoundInstance): Float = SoundManagerFeature.adjust(instance, volume)
}

package de.xclipsen.ircbridge.mixin

import com.mojang.blaze3d.audio.Channel
import org.lwjgl.openal.AL10
import org.spongepowered.asm.mixin.Final
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** OpenAL caps every source at full volume; a Sound Manager level above 100 % raises that cap. Vanilla never passes 1.0. */
@Mixin(Channel::class)
abstract class AudioChannelMixin {
	@Shadow
	@Final
	private var source: Int = 0

	@Inject(method = ["setVolume(F)V"], at = [At("HEAD")])
	private fun xclipsenAllowLouder(volume: Float, ci: CallbackInfo) {
		if (volume > 1.0f) AL10.alSourcef(source, AL10.AL_MAX_GAIN, volume)
	}
}

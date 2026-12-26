package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.effects.ParticleManagerFeature
import net.minecraft.client.particle.Particle
import net.minecraft.client.particle.ParticleEngine
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Leaves out some of a block's splinters while the Particle Manager runs them at less than 100 %. */
@Mixin(ParticleEngine::class)
abstract class ParticleEngineMixin {
	@Inject(method = ["add"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenSkipSplinter(particle: Particle, ci: CallbackInfo) {
		if (ParticleManagerFeature.skipsSplinter()) ci.cancel()
	}
}

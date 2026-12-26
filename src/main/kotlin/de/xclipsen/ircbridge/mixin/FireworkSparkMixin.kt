package de.xclipsen.ircbridge.mixin

import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation
import de.xclipsen.ircbridge.effects.ParticleManagerFeature
import it.unimi.dsi.fastutil.ints.IntList
import net.minecraft.client.particle.FireworkParticles
import net.minecraft.client.particle.Particle
import net.minecraft.client.particle.ParticleEngine
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.particles.ParticleTypes
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** A firework makes its sparks and its flash in the particle engine itself, past the level; the Particle Manager's levels apply here. */
@Mixin(FireworkParticles.Starter::class)
abstract class FireworkSparkMixin {
	@Shadow
	protected abstract fun createParticle(
		x: Double, y: Double, z: Double, xa: Double, ya: Double, za: Double,
		rgbColors: IntList, fadeColors: IntList, trail: Boolean, twinkle: Boolean,
	)

	@Inject(method = ["createParticle"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenSparkLevel(
		x: Double, y: Double, z: Double, xa: Double, ya: Double, za: Double,
		rgbColors: IntList, fadeColors: IntList, trail: Boolean, twinkle: Boolean, ci: CallbackInfo,
	) {
		when (ParticleManagerFeature.copies(ParticleTypes.FIREWORK)) {
			0 -> ci.cancel()
			2 -> ParticleManagerFeature.addCopy {
				createParticle(
					x + ParticleManagerFeature.jitter(), y + ParticleManagerFeature.jitter(), z + ParticleManagerFeature.jitter(),
					xa, ya, za, rgbColors, fadeColors, trail, twinkle,
				)
			}
		}
	}

	/** The flash of the explosion; a second one would only cover the first. */
	@WrapOperation(
		method = ["tick"],
		at = [At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleEngine;createParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)Lnet/minecraft/client/particle/Particle;")],
	)
	private fun xclipsenFlashLevel(
		engine: ParticleEngine, options: ParticleOptions, x: Double, y: Double, z: Double, xa: Double, ya: Double, za: Double,
		original: Operation<Particle>,
	): Particle? = if (ParticleManagerFeature.copies(options.type) == 0) null else original.call(engine, options, x, y, z, xa, ya, za)
}

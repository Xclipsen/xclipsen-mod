package de.xclipsen.ircbridge.mixin

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod
import com.llamalad7.mixinextras.injector.wrapoperation.Operation
import de.xclipsen.ircbridge.FireFreezeFeature
import de.xclipsen.ircbridge.MiningDiagnostics
import de.xclipsen.ircbridge.SilentDisconnectFeature
import de.xclipsen.ircbridge.effects.ParticleManagerFeature
import de.xclipsen.ircbridge.SvenSolverFeature
import de.xclipsen.ircbridge.mobkill.MobKillingBot
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.Entity
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.Holder
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundSource
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(ClientLevel::class)
abstract class ClientWorldMixin {
	// Only deliberate local disconnects come through here; kicks and lost connections close the connection directly.
	@Inject(
		method = ["disconnect(Lnet/minecraft/network/chat/Component;)V"],
		at = [At("HEAD")],
	)
	private fun onDisconnect(message: Component, ci: CallbackInfo) {
		SilentDisconnectFeature.onDisconnectStarting()
	}

	/**
	 * Mining diagnostic: after a block-changed ack the prediction handler sets each predicted block to the state the
	 * server last sent; a difference means the server overrode the client's prediction (read-only).
	 */
	@Inject(
		method = ["syncBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/phys/Vec3;)V"],
		at = [At("HEAD")],
	)
	private fun onSyncBlockState(pos: BlockPos, state: BlockState, playerPos: Vec3, ci: CallbackInfo) {
		if (MiningDiagnostics.recording) MiningDiagnostics.onPredictionSettled((this as Any) as ClientLevel, pos, state)
	}

	@Inject(
		method = ["playSeededSound(Lnet/minecraft/world/entity/Entity;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V"],
		at = [At("HEAD")],
	)
	private fun onPlaySound(
		except: Entity?,
		x: Double,
		y: Double,
		z: Double,
		sound: Holder<SoundEvent>,
		category: SoundSource,
		volume: Float,
		pitch: Float,
		seed: Long,
		ci: CallbackInfo,
	) {
		FireFreezeFeature.onSound(x, y, z, sound, category, volume, pitch)
		if (SvenSolverFeature.listening) SvenSolverFeature.onSound(sound.value().location().toString(), x, y, z)
		if (MobKillingBot.wantsParticles) MobKillingBot.onSound(sound.value().location().toString(), x, y, z)
	}

	@Inject(
		method = ["addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"],
		at = [At("HEAD")],
		cancellable = true,
	)
	private fun onAddParticleClient(
		parameters: ParticleOptions,
		x: Double,
		y: Double,
		z: Double,
		velocityX: Double,
		velocityY: Double,
		velocityZ: Double,
		ci: CallbackInfo,
	) {
		if (FireFreezeFeature.shouldSuppressParticle(parameters, x, y, z, velocityX, velocityY, velocityZ)) {
			ci.cancel()
		}
	}

	@Inject(
		method = ["addParticle(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V"],
		at = [At("HEAD")],
		cancellable = true,
	)
	private fun onAddParticleClientWithFlags(
		parameters: ParticleOptions,
		alwaysSpawn: Boolean,
		canSpawnOnMinimal: Boolean,
		x: Double,
		y: Double,
		z: Double,
		velocityX: Double,
		velocityY: Double,
		velocityZ: Double,
		ci: CallbackInfo,
	) {
		if (FireFreezeFeature.shouldSuppressParticle(parameters, x, y, z, velocityX, velocityY, velocityZ)) {
			ci.cancel()
		}
	}

	@Shadow
	protected abstract fun doAddParticle(
		particle: ParticleOptions, overrideLimiter: Boolean, alwaysShowParticles: Boolean,
		x: Double, y: Double, z: Double, xd: Double, yd: Double, zd: Double,
	)

	// Every client particle path, including always-visible ones such as campfire smoke, ends here.
	@Inject(
		method = ["doAddParticle(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V"],
		at = [At("HEAD")],
		cancellable = true,
	)
	private fun onDoAddParticle(
		parameters: ParticleOptions,
		alwaysSpawn: Boolean,
		alwaysShowOnMinimal: Boolean,
		x: Double,
		y: Double,
		z: Double,
		velocityX: Double,
		velocityY: Double,
		velocityZ: Double,
		ci: CallbackInfo,
	) {
		when (ParticleManagerFeature.copies(parameters.type)) {
			0 -> ci.cancel()
			2 -> ParticleManagerFeature.addCopy {
				doAddParticle(
					parameters, alwaysSpawn, alwaysShowOnMinimal,
					x + ParticleManagerFeature.jitter(), y + ParticleManagerFeature.jitter(), z + ParticleManagerFeature.jitter(),
					velocityX, velocityY, velocityZ,
				)
			}
		}
	}

	// Block splinters go straight into the particle engine.
	@WrapMethod(method = ["addDestroyBlockEffect"])
	private fun xclipsenBreakSplinters(pos: BlockPos, blockState: BlockState, original: Operation<Void>) =
		ParticleManagerFeature.blockEffect(broken = true) { original.call(pos, blockState) }

	@WrapMethod(method = ["addBreakingParticles"])
	private fun xclipsenHitSplinters(pos: BlockPos, direction: Direction, blockState: BlockState, original: Operation<Void>) =
		ParticleManagerFeature.blockEffect(broken = false) { original.call(pos, direction, blockState) }
}

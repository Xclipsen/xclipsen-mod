package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.CorpseEspFeature
import de.xclipsen.ircbridge.BlazeSlayerFeature
import de.xclipsen.ircbridge.DuplicoEspFeature
import de.xclipsen.ircbridge.HideyhoEspFeature
import de.xclipsen.ircbridge.M5Feature
import de.xclipsen.ircbridge.ShulkerGlowFeature
import de.xclipsen.ircbridge.SvenSolverFeature
import de.xclipsen.ircbridge.CustomEspFeature
import net.minecraft.world.entity.Entity
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(Entity::class)
abstract class EntityGlowMixin {
	@Inject(method = ["isCurrentlyGlowing"], at = [At("HEAD")], cancellable = true)
	private fun forceShulkerGlow(cir: CallbackInfoReturnable<Boolean>) {
		val entity = this as Entity
		if (CustomEspFeature.shouldGlow(entity) || ShulkerGlowFeature.shouldGlow(entity) || CorpseEspFeature.shouldGlow(entity) || M5Feature.shouldGlow(entity) || BlazeSlayerFeature.shouldGlow(entity) || DuplicoEspFeature.shouldGlow(entity) || HideyhoEspFeature.shouldGlow(entity) || SvenSolverFeature.shouldGlow(entity)) {
			cir.returnValue = true
		} else if (SvenSolverFeature.hidesGlow(entity)) {
			cir.returnValue = false
		}
	}

	@Inject(method = ["getTeamColor"], at = [At("HEAD")], cancellable = true)
	private fun forceShulkerGlowColor(cir: CallbackInfoReturnable<Int>) {
		val entity = this as Entity
		ShulkerGlowFeature.colorValue(entity)?.let {
			cir.returnValue = it
			return
		}
		CorpseEspFeature.colorValue(entity)?.let {
			cir.returnValue = it
			return
		}
		M5Feature.colorValue(entity)?.let {
			cir.returnValue = it
			return
		}
		BlazeSlayerFeature.colorValue(entity)?.let {
			cir.returnValue = it
			return
		}
		DuplicoEspFeature.colorValue(entity)?.let {
			cir.returnValue = it
			return
		}
		HideyhoEspFeature.colorValue(entity)?.let {
			cir.returnValue = it
			return
		}
		SvenSolverFeature.colorValue(entity)?.let {
			cir.returnValue = it
			return
		}
		CustomEspFeature.colorValue(entity)?.let {
			cir.returnValue = it
		}
	}

	@Inject(method = ["shouldRenderAtSqrDistance(D)Z"], at = [At("HEAD")], cancellable = true)
	private fun forceShulkerGlowRenderDistance(distance: Double, cir: CallbackInfoReturnable<Boolean>) {
		val entity = this as Entity
		if (CustomEspFeature.shouldGlow(entity) || ShulkerGlowFeature.shouldGlow(entity) || CorpseEspFeature.shouldGlow(entity) || M5Feature.shouldGlow(entity) || BlazeSlayerFeature.shouldGlow(entity) || DuplicoEspFeature.shouldGlow(entity) || HideyhoEspFeature.shouldGlow(entity) || SvenSolverFeature.shouldGlow(entity)) {
			cir.returnValue = true
		}
	}
}

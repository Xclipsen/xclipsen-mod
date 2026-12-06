package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.ForagingCleanupFeature
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.world.entity.Entity
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** Skips rendering of entities a client-side cleanup hides, such as the floating tree block displays on Galatea. */
@Mixin(EntityRenderer::class)
abstract class EntityRendererCullMixin {
	@Inject(
		method = ["shouldRender(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDF)Z"],
		at = [At("HEAD")],
		cancellable = true,
	)
	private fun hideCleanedEntities(
		entity: Entity,
		frustum: Frustum,
		cameraX: Double,
		cameraY: Double,
		cameraZ: Double,
		partialTick: Float,
		cir: CallbackInfoReturnable<Boolean>,
	) {
		if (ForagingCleanupFeature.shouldHideEntity(entity)) cir.returnValue = false
	}
}

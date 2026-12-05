package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.LunarCosmeticsFeature
import de.xclipsen.ircbridge.cosmetics.LunarCosmeticLayer
import de.xclipsen.ircbridge.cosmetics.LunarMotion
import net.minecraft.client.model.player.PlayerModel
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.client.renderer.entity.RenderLayerParent
import net.minecraft.client.renderer.entity.player.AvatarRenderer
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.world.entity.Avatar
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(AvatarRenderer::class)
abstract class LunarAvatarRendererMixin {
	@Suppress("UNCHECKED_CAST")
	@Inject(method = ["<init>"], at = [At("TAIL")])
	private fun addLunarLayer(context: EntityRendererProvider.Context, slim: Boolean, ci: CallbackInfo) {
		(this as LunarLivingRendererInvoker).xclipsenAddLunarLayer(LunarCosmeticLayer(this as RenderLayerParent<AvatarRenderState, PlayerModel>, slim))
	}

	@Inject(method = ["extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V"], at = [At("TAIL")])
	private fun extractLunarState(avatar: Avatar, state: AvatarRenderState, partialTick: Float, ci: CallbackInfo) {
		val player = avatar as? AbstractClientPlayer
		val snapshot = player?.let(LunarCosmeticsFeature::snapshotFor)
		state.setData(LunarCosmeticsFeature.RENDER_STATE_KEY, snapshot)
		state.setData(LunarCosmeticsFeature.PREVIEW_STATE_KEY, LunarCosmeticsFeature.isExtractingPreview())
		state.setData(LunarMotion.KEY, if (snapshot != null) LunarMotion.capture(player) else null)
	}
}

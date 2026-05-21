package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.FireFreezeFeature
import net.minecraft.client.render.command.OrderedRenderCommandQueue
import net.minecraft.client.render.entity.WitherSkullEntityRenderer
import net.minecraft.client.render.entity.state.WitherSkullEntityRenderState
import net.minecraft.client.render.state.CameraRenderState
import net.minecraft.client.util.math.MatrixStack
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(WitherSkullEntityRenderer::class)
abstract class WitherSkullEntityRendererMixin {
	@Inject(
		method = ["render(Lnet/minecraft/client/render/entity/state/WitherSkullEntityRenderState;Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/command/OrderedRenderCommandQueue;Lnet/minecraft/client/render/state/CameraRenderState;)V"],
		at = [At("HEAD")],
		cancellable = true,
	)
	private fun suppressFireFreezeSkull(
		state: WitherSkullEntityRenderState,
		matrices: MatrixStack,
		queue: OrderedRenderCommandQueue,
		cameraState: CameraRenderState,
		ci: CallbackInfo,
	) {
		if (FireFreezeFeature.shouldSuppressEntityRender(state)) {
			ci.cancel()
		}
	}
}

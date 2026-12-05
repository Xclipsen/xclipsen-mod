package de.xclipsen.ircbridge.mixin

import net.minecraft.client.renderer.entity.LivingEntityRenderer
import net.minecraft.client.renderer.entity.layers.RenderLayer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Invoker

@Mixin(LivingEntityRenderer::class)
interface LunarLivingRendererInvoker {
	@Invoker("addLayer")
	fun xclipsenAddLunarLayer(layer: RenderLayer<*, *>): Boolean
}

package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.SkyblockerCustomFeature
import net.minecraft.client.model.Model
import net.minecraft.client.render.command.OrderedRenderCommandQueue
import net.minecraft.client.render.entity.equipment.EquipmentModel
import net.minecraft.client.render.entity.equipment.EquipmentRenderer
import net.minecraft.client.util.math.MatrixStack
import net.minecraft.item.ItemStack
import net.minecraft.item.equipment.EquipmentAsset
import net.minecraft.registry.RegistryKey
import net.minecraft.util.Identifier
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.ModifyVariable

@Mixin(EquipmentRenderer::class)
abstract class CustomEquipmentRendererMixin {
	@ModifyVariable(
		method = ["render(Lnet/minecraft/client/render/entity/equipment/EquipmentModel\$LayerType;Lnet/minecraft/registry/RegistryKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/item/ItemStack;Lnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/command/OrderedRenderCommandQueue;ILnet/minecraft/util/Identifier;II)V"],
		at = At("HEAD"),
		argsOnly = true,
		ordinal = 0,
	)
	private fun <S> xclipsenCustomArmorAsset(
		assetKey: RegistryKey<EquipmentAsset>,
		layerType: EquipmentModel.LayerType,
		ignoredAssetKey: RegistryKey<EquipmentAsset>,
		model: Model<S>,
		state: S,
		stack: ItemStack,
		matrices: MatrixStack,
		queue: OrderedRenderCommandQueue,
		light: Int,
		texture: Identifier,
		dyedColor: Int,
		glint: Int,
	): RegistryKey<EquipmentAsset> = SkyblockerCustomFeature.customArmorAsset(stack) ?: assetKey
}

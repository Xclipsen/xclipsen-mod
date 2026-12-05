package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.ItemUpdateFixFeature
import net.minecraft.client.player.FirstPersonHandsAndItems
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.item.ItemStack
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(FirstPersonHandsAndItems::class)
abstract class ItemInHandRendererMixin {
	@Inject(method = ["shouldInstantlyReplaceVisibleItem"], at = [At("HEAD")], cancellable = true)
	private fun preserveUseAnimation(
		visibleStack: ItemStack,
		updatedStack: ItemStack,
		player: LocalPlayer,
		cir: CallbackInfoReturnable<Boolean>,
	) {
		if (ItemUpdateFixFeature.representsSameItem(visibleStack, updatedStack)) {
			cir.returnValue = true
		}
	}
}

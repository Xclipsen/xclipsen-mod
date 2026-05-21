package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.SkyblockerCustomFeature
import net.minecraft.item.ItemStack
import net.minecraft.text.Text
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(ItemStack::class)
abstract class CustomItemStackMixin {
	@Inject(method = ["getName"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenCustomItemName(cir: CallbackInfoReturnable<Text>) {
		val stack = this as ItemStack
		SkyblockerCustomFeature.customName(SkyblockerCustomFeature.itemUuid(stack))?.let { cir.returnValue = it }
	}
}

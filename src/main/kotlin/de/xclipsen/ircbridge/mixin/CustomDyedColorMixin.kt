package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.SkyblockerCustomFeature
import net.minecraft.component.type.DyedColorComponent
import net.minecraft.item.ItemStack
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(DyedColorComponent::class)
abstract class CustomDyedColorMixin {
	companion object {
		@JvmStatic
		@Inject(method = ["getColor"], at = [At("HEAD")], cancellable = true)
		private fun xclipsenCustomDyeColor(stack: ItemStack, defaultColor: Int, cir: CallbackInfoReturnable<Int>) {
			SkyblockerCustomFeature.customDyeColor(stack)?.let { cir.returnValue = 0xFF000000.toInt() or (it and 0xFFFFFF) }
		}
	}
}

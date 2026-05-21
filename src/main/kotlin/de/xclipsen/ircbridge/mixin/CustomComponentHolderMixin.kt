package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.SkyblockerCustomFeature
import net.minecraft.component.ComponentHolder
import net.minecraft.component.ComponentType
import net.minecraft.component.DataComponentTypes
import net.minecraft.item.ItemStack
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

@Mixin(ComponentHolder::class)
interface CustomComponentHolderMixin {
	@Inject(method = ["get"], at = [At("HEAD")], cancellable = true)
	private fun <T> xclipsenCustomComponents(type: ComponentType<out T>, cir: CallbackInfoReturnable<T>) {
		val stack = this as? ItemStack ?: return
		@Suppress("UNCHECKED_CAST")
		when (type) {
			DataComponentTypes.TRIM -> SkyblockerCustomFeature.customArmorTrim(stack)?.let { cir.returnValue = it as T }
			DataComponentTypes.PROFILE -> SkyblockerCustomFeature.customProfile(stack)?.let { cir.returnValue = it as T }
			DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE -> SkyblockerCustomFeature.customGlint(stack)?.let { cir.returnValue = it as T }
			DataComponentTypes.ITEM_MODEL -> SkyblockerCustomFeature.customItemModel(stack)?.let { cir.returnValue = it as T }
		}
	}
}

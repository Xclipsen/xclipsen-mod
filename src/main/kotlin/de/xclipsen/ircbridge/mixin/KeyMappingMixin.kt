package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.MousematFarmingKeybinds
import net.minecraft.client.KeyMapping
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/** Mousemat Farming Keybinds: remaps the vanilla farming actions to their event-tracked override inputs while active. */
@Mixin(KeyMapping::class)
abstract class KeyMappingMixin {
	@Inject(method = ["isDown()Z"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenFarmingKeybindIsDown(cir: CallbackInfoReturnable<Boolean>) {
		val result = MousematFarmingKeybinds.overrideIsDown((this as Any) as KeyMapping)
		if (result >= 0) cir.returnValue = result == 1
	}

	@Inject(method = ["consumeClick()Z"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenFarmingKeybindConsumeClick(cir: CallbackInfoReturnable<Boolean>) {
		val result = MousematFarmingKeybinds.overrideConsumeClick((this as Any) as KeyMapping)
		if (result >= 0) cir.returnValue = result == 1
	}
}

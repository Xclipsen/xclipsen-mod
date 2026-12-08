package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.MousematFarmingKeybinds
import de.xclipsen.ircbridge.automation.AutomationControl
import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.client.KeyMapping
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/**
 * Key overrides: the inputs of the bot that drives the player win while it runs ([AutomationControl]), then the shared
 * automation inputs (hotbar keys, use clicks and sneak of a bot or the etherwarp waypoint assist); otherwise Mousemat
 * Farming Keybinds remap the vanilla farming actions to their event-tracked override inputs while active.
 */
@Mixin(KeyMapping::class)
abstract class KeyMappingMixin {
	@Inject(method = ["isDown()Z"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenFarmingKeybindIsDown(cir: CallbackInfoReturnable<Boolean>) {
		val mapping = (this as Any) as KeyMapping
		val bot = AutomationControl.overrideIsDown(mapping)
		if (bot >= 0) {
			cir.returnValue = bot == 1
			return
		}
		val automation = AutomationInput.overrideIsDown(mapping)
		if (automation >= 0) {
			cir.returnValue = automation == 1
			return
		}
		val result = MousematFarmingKeybinds.overrideIsDown(mapping)
		if (result >= 0) cir.returnValue = result == 1
	}

	@Inject(method = ["consumeClick()Z"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenFarmingKeybindConsumeClick(cir: CallbackInfoReturnable<Boolean>) {
		val mapping = (this as Any) as KeyMapping
		val automation = AutomationInput.overrideConsumeClick(mapping)
		if (automation >= 0) {
			cir.returnValue = automation == 1
			return
		}
		val result = MousematFarmingKeybinds.overrideConsumeClick(mapping)
		if (result >= 0) cir.returnValue = result == 1
	}
}

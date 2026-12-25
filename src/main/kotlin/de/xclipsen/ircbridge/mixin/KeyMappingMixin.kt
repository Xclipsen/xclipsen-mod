package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.MousematFarmingKeybinds
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.travel.WalkKeys
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import net.minecraft.client.KeyMapping
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable

/**
 * Key overrides: the Hideonleaf bot's inputs win while it runs, then the shared automation inputs (hotbar keys, use
 * clicks and sneak of the bot or the etherwarp waypoint assist); otherwise Mousemat Farming Keybinds remap the vanilla
 * farming actions to their event-tracked override inputs while active.
 */
@Mixin(KeyMapping::class)
abstract class KeyMappingMixin {
	@Inject(method = ["isDown()Z"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenFarmingKeybindIsDown(cir: CallbackInfoReturnable<Boolean>) {
		val mapping = (this as Any) as KeyMapping
		val bot = HideonleafBot.overrideIsDown(mapping)
		if (bot >= 0) {
			cir.returnValue = bot == 1
			return
		}
		// Movement keys of the commission walker (WalkKeys), only while it walks.
		val walk = WalkKeys.overrideIsDown(mapping)
		if (walk >= 0) {
			cir.returnValue = walk == 1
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

package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.SilentDisconnectFeature
import de.xclipsen.ircbridge.automation.AotvNoInteract
import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(Minecraft::class)
abstract class MinecraftClientMixin {
	// Silent Disconnect postpones leaving until Hypixel confirmed the offline status, then calls this again.
	@Inject(
		method = ["disconnectFromWorld(Lnet/minecraft/network/chat/Component;)V"],
		at = [At("HEAD")],
		cancellable = true,
	)
	private fun onDisconnectFromWorld(message: Component, ci: CallbackInfo) {
		if (SilentDisconnectFeature.shouldDelayDisconnect(message)) {
			ci.cancel()
		}
	}

	// Automated AOTV clicks ignore entities under the crosshair (AotvNoInteract); the real result is restored afterwards.
	@Inject(method = ["startUseItem()V"], at = [At("HEAD")])
	private fun xclipsenBeforeStartUseItem(ci: CallbackInfo) {
		AutomationInput.onStartUseItem()
		AotvNoInteract.beforeUse((this as Any) as Minecraft)
	}

	@Inject(method = ["startUseItem()V"], at = [At("RETURN")])
	private fun xclipsenAfterStartUseItem(ci: CallbackInfo) {
		AotvNoInteract.afterUse((this as Any) as Minecraft)
	}

	@Inject(
		method = ["stop()V"],
		at = [At("HEAD")],
		cancellable = true,
	)
	private fun onStop(ci: CallbackInfo) {
		if (SilentDisconnectFeature.shouldDelayStop()) {
			ci.cancel()
		}
	}
}
